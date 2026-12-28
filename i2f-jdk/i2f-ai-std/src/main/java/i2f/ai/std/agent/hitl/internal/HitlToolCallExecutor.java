package i2f.ai.std.agent.hitl.internal;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.message.HitlMessageStage;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.agent.hitl.tool.HitlToolPreCalledResult;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.ToolCallContextHolder;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.ToolRawHelper;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tools.core.DynamicToolLoaderTools;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 工具调用执行协作组件
 * <p>
 * 执行历史末条 assistant(tool_calls) 中记录的工具调用：包括幂等跳过、审批判定、外部预执行结果、
 * 结构化临时工具、并行执行与超时占位、顺序对齐、单工具调用限额与同参数失败熔断、工具回填事件发射。
 *
 * @author Ice2Faith
 * @date 2026/12/14
 * @desc 工具调用执行
 */
public class HitlToolCallExecutor {

    protected final HitlAgent agent;

    public HitlToolCallExecutor(HitlAgent agent) {
        this.agent = agent;
    }

    /**
     * 执行工具调用并将结果回填至 session 与 modelReq（兼容入口）
     */
    public void execute(HitlAgentSession session, AiRequest modelReq) {
        execute(session, modelReq, null);
    }

    /**
     * 执行工具调用并将结果回填至 session 与 modelReq（携带本轮插件上下文）
     */
    public void execute(HitlAgentSession session, AiRequest modelReq, HitlTurnContext turn) {
        HitlAgentContext ctx = session.getContext();
        if (turn == null) {
            turn = agent.createTurnContext(session);
        }
        if (turn.getModelReq() == null && modelReq != null) {
            turn.setModelReq(modelReq);
        }

        // 从尾部向前扫描：收集已执行的 tool 消息，定位最近一条 assistant 消息
        Map<String, ToolMessage> passedToolCallIdMap = new ConcurrentHashMap<>();
        AssistantMessage lastAssistantMsg = null;
        List<AiMessage> modelMessages = modelReq.getMessageList();
        for (int i = modelMessages.size() - 1; i >= 0; i--) {
            AiMessage msg = modelMessages.get(i);
            if (msg instanceof AssistantMessage) {
                lastAssistantMsg = (AssistantMessage) msg;
                break;
            } else if (msg instanceof ToolMessage) {
                ToolMessage toolMsg = (ToolMessage) msg;
                passedToolCallIdMap.put(toolMsg.getId(), toolMsg);
            } else {
                // 其他任意类型消息，直接跳过
                break;
            }
        }

        if (lastAssistantMsg == null) {
            return;
        }

        List<ToolCallRequest> callList = lastAssistantMsg.getToolCallRequestList();
        if (callList == null || callList.isEmpty()) {
            return;
        }

        // 设置动态工具加载容器
        List<ToolDefinition> loadedToolList = new CopyOnWriteArrayList<>();
        DynamicToolLoaderTools.setLoadedTools(loadedToolList);

        Set<String> prePassedCallIds = new HashSet<>(passedToolCallIdMap.keySet());

        HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_PROGRESS, "工具调用中...");

        // 预处理：LRU 前置更新与全局工具调用次数限制
        prepareCalls(session, callList);

        // 并行/串行执行
        HitlRuntimeContext runtime = agent.resolveRuntime(session);
        CountDownLatch latch = new CountDownLatch(callList.size());
        for (ToolCallRequest callRequest : callList) {
            if (callRequest == null) {
                latch.countDown();
                continue;
            }
            Map<String, Object> contextMap = ToolCallContextHolder.copyOf();
            Runnable toolTask = buildToolTask(session, callRequest, passedToolCallIdMap, contextMap, latch, turn);
            if (ctx.isEnableParallelToolCalls()) {
                runtime.toolPool().submit(toolTask);
            } else {
                toolTask.run();
            }
        }

        try {
            latch.await(ctx.getToolCallMaxWaitTimeoutSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("thread interrupted!");
        }

        // 回填调用加载的工具，维护 LRU 列表，LLM主动加载的工具，提到头部
        if (ctx.isEnableLruTools()) {
            List<String> names = ensureLruToolNames(session);
            for (ToolDefinition tool : loadedToolList) {
                if (tool == null || tool.getName() == null) {
                    continue;
                }
                names.remove(tool.getName());
                names.add(0, tool.getName());
            }
        }

        // 处理工具调用超时的结果
        for (ToolCallRequest call : callList) {
            if (call == null) {
                continue;
            }
            String callId = call.getId();
            if (!passedToolCallIdMap.containsKey(callId)) {
                ToolMessage toolMsg = buildToolMessage(callId, "[warn] tool execute timeout!", call);
                passedToolCallIdMap.put(callId, toolMsg);
            }
        }

        // 回填结果并发射事件
        appendToolMessages(session, modelReq, callList, passedToolCallIdMap, prePassedCallIds, turn);
    }

    /**
     * 预处理：LRU 使用序更新、全局工具调用次数限制判定（避免并行任务执行期间并发修改审批表）
     */
    protected void prepareCalls(HitlAgentSession session, List<ToolCallRequest> callList) {
        HitlAgentContext ctx = session.getContext();
        for (ToolCallRequest callRequest : callList) {
            if (callRequest == null) {
                continue;
            }
            // 配合LRU工具，实际被调用的工具提到头部
            if (ctx.isEnableLruTools()) {
                List<String> lruToolNames = ensureLruToolNames(session);
                // 结构化输出调用不参与 LRU
                if (!isStructureResultCall(session, callRequest)) {
                    String name = callRequest.getName();
                    lruToolNames.remove(name);
                    lruToolNames.add(0, name);
                }
            }

            session.setCurrentToolCallCount(session.getCurrentToolCallCount() + 1);
            if (ctx.getMaxToolCallCount() >= 0
                    && session.getCurrentToolCallCount() >= ctx.getMaxToolCallCount()) {
                // 超过工具最大调用次数限制，直接拒绝
                if (session.getToolCallApprovalList() == null) {
                    session.setToolCallApprovalList(new ArrayList<>());
                }
                HitlToolCallApproval approval = new HitlToolCallApproval();
                approval.setId(callRequest.getId());
                approval.setReject(true);
                approval.setRejectReason("tool call count limited, please stop call, unless user un-limited");
                session.getToolCallApprovalList().add(approval);
            }
        }
    }

    /**
     * 构建单个工具调用任务
     */
    protected Runnable buildToolTask(HitlAgentSession session,
                                     ToolCallRequest callRequest,
                                     Map<String, ToolMessage> passedToolCallIdMap,
                                     Map<String, Object> contextMap,
                                     CountDownLatch latch,
                                     HitlTurnContext turn) {
        final String callId = callRequest.getId();
        return () -> {
            try {
                // 注入工具调用上下文
                ToolCallContextHolder.replaceAs(contextMap);

                // 处理已经完成调用的工具调用，进行跳过
                if (passedToolCallIdMap.containsKey(callId)) {
                    return;
                }

                // 工具调用结果
                Object callRet = executeCall(session, turn, callRequest);

                // 转换结果为字符串
                if (callRet instanceof CharSequence) {
                    callRet = String.valueOf(callRet);
                } else {
                    callRet = agent.resolveRuntime(session).jsonSerializer().serialize(callRet);
                }

                // 添加工具调用结果
                ToolMessage toolMsg = buildToolMessage(callId, String.valueOf(callRet), callRequest);
                passedToolCallIdMap.put(toolMsg.getId(), toolMsg);
            } catch (Throwable e) {
                // 任务内部异常兜底：生成错误占位 ToolMessage 保证配对，避免串行模式下被误判为超时
                ToolMessage errorMsg = buildToolMessage(callId,
                        "call tool error! " + e.getClass() + ": " + e.getMessage(), callRequest);
                passedToolCallIdMap.putIfAbsent(callId, errorMsg);
            } finally {
                ToolCallContextHolder.clear();
                latch.countDown();
            }
        };
    }

    /**
     * 执行单次工具调用（兼容入口）
     */
    protected Object executeCall(HitlAgentSession session, ToolCallRequest callRequest) {
        return executeCall(session, agent.createTurnContext(session), callRequest);
    }

    /**
     * 执行单次工具调用（审批判定、预执行结果、结构化临时工具、内部工具代理、限额与失败熔断）
     */
    protected Object executeCall(HitlAgentSession session, HitlTurnContext turn, ToolCallRequest callRequest) {
        HitlAgentContext ctx = session.getContext();
        boolean structureCall = isStructureResultCall(session, callRequest);

        // 单工具限额与同参数失败熔断
        if (!structureCall) {
            String limitError = checkSingleToolLimits(session, ctx, callRequest);
            if (limitError != null) {
                return limitError;
            }
        }

        Object callRet = null;
        try {
            // 判断工具调用授权：审批拒绝直接返回拒绝占位，不累计同参数失败次数（不参与熔断）
            String rejectReason = checkApproval(session, callRequest);
            if (rejectReason != null) {
                return "call tool error! " + IllegalStateException.class + ": user reject tool execute" + rejectReason;
            }

            // 前置处理外部完成工具调用
            boolean resolved = false;
            List<HitlToolPreCalledResult> preCalledResultList = session.getToolPreCalledResultList();
            if (preCalledResultList != null && !preCalledResultList.isEmpty()) {
                for (HitlToolPreCalledResult preResult : preCalledResultList) {
                    if (preResult == null) {
                        continue;
                    }
                    if (callRequest.getId() != null && callRequest.getId().equals(preResult.getId())) {
                        callRet = preResult.getContent();
                        resolved = true;
                        break;
                    }
                }
            }

            // 处理结构化输出调用
            ToolRawDefinition structureResultTool = session.getStructureResultTool();
            HitlRuntimeContext runtime = agent.resolveRuntime(session);
            if (structureResultTool != null
                    && structureResultTool.getName() != null
                    && structureResultTool.getName().equals(callRequest.getName())) {
                Map<String, Object> callParams = runtime.jsonSerializer().deserializeAsMap(callRequest.getArguments());
                callRet = ToolRawHelper.invokeTool(structureResultTool, callParams);
                resolved = true;
            }

            // 内部代理进行工具调用
            if (!resolved) {
                ToolManager toolManager = runtime.toolManager();
                if (!ctx.isEnableTools() || toolManager == null) {
                    throw new IllegalStateException("current not enabled tool execute environment!");
                }
                if (!toolManager.support(callRequest)) {
                    throw new IllegalArgumentException("cannot found tool definition: " + callRequest.getName());
                }
                // 工具调用环绕链接管 ToolManager.callTool（旧拦截器适配器位于链最内层）
                callRet = agent.invokeToolCallAround(session, turn, callRequest, toolManager);
            }
        } catch (Throwable e) {
            if (!structureCall) {
                incrementFailure(session, callRequest);
            }
            callRet = "call tool error! " + e.getClass() + ": " + e.getMessage();
        }
        return callRet;
    }

    /**
     * 审批表判定：命中拒绝项返回拒绝原因文本（无原因时为空串），否则返回 null
     */
    protected String checkApproval(HitlAgentSession session, ToolCallRequest callRequest) {
        List<HitlToolCallApproval> callApprovalList = session.getToolCallApprovalList();
        if (callApprovalList == null || callApprovalList.isEmpty()) {
            return null;
        }
        String callId = callRequest.getId();
        if (callId == null) {
            return null;
        }
        for (HitlToolCallApproval approval : callApprovalList) {
            if (approval == null) {
                continue;
            }
            if (!callId.equals(approval.getId())) {
                continue;
            }
            if (approval.isReject()) {
                String rejectReason = approval.getRejectReason();
                if (rejectReason == null || rejectReason.isEmpty()) {
                    rejectReason = "";
                } else {
                    rejectReason = ", reason is : " + rejectReason;
                }
                return rejectReason;
            }
        }
        return null;
    }

    /**
     * 单工具限额校验：同工具同参数失败次数熔断与单工具调用次数上限（超限返回占位错误文本），并递增调用计数
     */
    protected String checkSingleToolLimits(HitlAgentSession session, HitlAgentContext ctx, ToolCallRequest callRequest) {
        String toolName = callRequest.getName();
        if (toolName == null) {
            toolName = "";
        }
        String arguments = callRequest.getArguments();

        // 同工具同参数失败次数熔断
        int maxFailure = ctx.getMaxSingleToolSameArgumentFailureCount();
        if (maxFailure > 0) {
            Integer count = session.getToolFailureCountMap().get(failureKey(toolName, arguments));
            if (count != null && count >= maxFailure) {
                return "error, tool [" + toolName + "] call failure count exceed limit count, please check arguments.";
            }
        }

        // 单工具调用次数上限
        int maxCall = ctx.getMaxSingleToolCallCount();
        if (maxCall > 0) {
            int count = session.getToolCallCountMap().merge(toolName, 1, Integer::sum);
            if (count > maxCall) {
                return "error, tool [" + toolName + "] call count exceed limit count.";
            }
        }
        return null;
    }

    protected void incrementFailure(HitlAgentSession session, ToolCallRequest callRequest) {
        String toolName = callRequest.getName();
        if (toolName == null) {
            toolName = "";
        }
        String key = failureKey(toolName, callRequest.getArguments());
        session.getToolFailureCountMap().merge(key, 1, Integer::sum);
    }

    protected static String failureKey(String toolName, String arguments) {
        return toolName + "##" + (arguments == null ? "" : arguments);
    }

    protected boolean isStructureResultCall(HitlAgentSession session, ToolCallRequest callRequest) {
        ToolRawDefinition tool = session.getStructureResultTool();
        if (tool == null || tool.getName() == null || callRequest.getName() == null) {
            return false;
        }
        return tool.getName().equals(callRequest.getName());
    }

    protected List<String> ensureLruToolNames(HitlAgentSession session) {
        if (session.getLruToolNames() == null) {
            session.setLruToolNames(new ArrayList<>());
        }
        return session.getLruToolNames();
    }

    protected ToolMessage buildToolMessage(String callId, String text, ToolCallRequest callRequest) {
        return new ToolMessage().toMutator()
                .set(u -> u::setId, callId)
                .set(u -> u::setText, text)
                .set(u -> u::setRequest, callRequest)
                .set(u -> u::setRawMessage, null)
                .done();
    }

    /**
     * 将工具结果回填到 modelReq 与 session 历史，并按最终消息顺序发射 echo_tool / tool 事件
     */
    protected void appendToolMessages(HitlAgentSession session,
                                      AiRequest modelReq,
                                      List<ToolCallRequest> callList,
                                      Map<String, ToolMessage> passedToolCallIdMap,
                                      Set<String> prePassedCallIds,
                                      HitlTurnContext turn) {
        HitlAgentContext ctx = session.getContext();
        if (ctx.isEnableAlignToolCallResultOrder()) {
            // 对齐模式：移除可能存在的预先进入的工具结果，再按 tool_calls 请求顺序回填
            removePrePassedToolMessages(session, modelReq, prePassedCallIds);
            for (ToolCallRequest call : callList) {
                if (call == null) {
                    continue;
                }
                ToolMessage toolMsg = passedToolCallIdMap.get(call.getId());
                if (toolMsg == null) {
                    continue;
                }
                appendToolResult(session, modelReq, toolMsg, prePassedCallIds.contains(call.getId()), turn);
            }
        } else {
            // 不对齐模式：直接将本轮新产生的工具结果追加
            for (Map.Entry<String, ToolMessage> entry : passedToolCallIdMap.entrySet()) {
                ToolMessage toolMsg = entry.getValue();
                if (toolMsg == null) {
                    continue;
                }
                if (prePassedCallIds.contains(toolMsg.getId())) {
                    continue;
                }
                appendToolResult(session, modelReq, toolMsg, false, turn);
            }
        }
    }

    /**
     * 移除之前已存在于末尾的工具结果（使用重建列表方式，兼容 CopyOnWriteArrayList）
     */
    protected void removePrePassedToolMessages(HitlAgentSession session, AiRequest modelReq, Set<String> prePassedCallIds) {
        if (prePassedCallIds == null || prePassedCallIds.isEmpty()) {
            return;
        }
        List<AiMessage> filteredModel = new ArrayList<>();
        for (AiMessage item : modelReq.getMessageList()) {
            if (item instanceof ToolMessage) {
                ToolMessage toolMsg = (ToolMessage) item;
                if (prePassedCallIds.contains(toolMsg.getId())) {
                    continue;
                }
            }
            filteredModel.add(item);
        }
        modelReq.setMessageList(new CopyOnWriteArrayList<>(filteredModel));

        List<HitlMessage> filteredHistory = new ArrayList<>();
        for (HitlMessage next : session.getMessageList()) {
            if (next == null) {
                continue;
            }
            AiMessage item = next.toAiMessage();
            if (item instanceof ToolMessage) {
                ToolMessage toolMsg = (ToolMessage) item;
                if (prePassedCallIds.contains(toolMsg.getId())) {
                    continue;
                }
            }
            filteredHistory.add(next);
        }
        session.setMessageList(new CopyOnWriteArrayList<>(filteredHistory));
    }

    protected void appendToolResult(HitlAgentSession session, AiRequest modelReq,
                                    ToolMessage toolMsg, boolean prePassed, HitlTurnContext turn) {
        modelReq.getMessageList().add(toolMsg);
        HitlMessage hitlToolMsg = agent.fromAiMessage(session, toolMsg);
        session.getMessageList().add(hitlToolMsg);
        // 工具结果回填阶段钩子（无论是否为预执行结果均触发）
        agent.fireMessageStage(session, turn, HitlMessageStage.TOOL_RESULT_APPENDED, hitlToolMsg);
        if (!prePassed) {
            // 按最终写入顺序发射工具回填事件
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_TOOL, hitlToolMsg);
            HitlEventEmitter.emit(session, HitlAgentEventType.TOOL, hitlToolMsg);
        }
    }

}
