package i2f.ai.std.agent.hitl;

import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.internal.*;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.hitl.runtime.impl.DefaultHitlRuntimeContext;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.agent.hitl.tool.impl.AnyTagAllowHitlToolCallApprovalStrategy;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolCallContextHolder;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.schema.JsonSchema;
import i2f.ai.std.tool.schema.data.FunctionJsonSchema;
import i2f.ai.std.tool.schema.method.JsonSchemaMethod;
import i2f.ai.std.tool.schema.method.JsonSchemaParameter;
import i2f.invokable.method.IMethod;
import i2f.mutator.BaseMutator;
import i2f.typeof.token.TypeToken;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * HitlAgent 通用 Agent 底座（无状态引擎 / 对外门面）
 * <p>
 * 三层模型与运行期依赖上下文：
 * <ul>
 *     <li>{@link HitlAgentContext} 控制面：配置 / 开关 / 策略 / 限额阈值（会话创建时注入）</li>
 *     <li>{@link HitlAgentSession} 单 Session 数据面：历史消息、运行态、待投递队列、事件消费</li>
 *     <li>{@link HitlAgent} 引擎：统一追加驱动、单飞锁、ReAct 循环与协作组件编排</li>
 *     <li>{@link HitlRuntimeContext} 运行期依赖上下文：模型、工具管理器、RAG、技能、JSON 序列化、工具线程池与 embedding 缓存</li>
 * </ul>
 * 公开入口：{@link #createSession}、{@link #append}、{@link #appendMessage}、{@link #resume}、{@link #resolveApproval}、{@link #complete}、{@link #completeAutoContinue}。
 * 所有输入统一经待投递队列在安全边界投递，驱动循环只由单飞持有者执行。
 *
 * @author Ice2Faith
 * @date 2026/12/7 10:00
 * @desc 通用 Agent 底座
 */
@Data
@NoArgsConstructor
public class HitlAgent implements BaseMutator<HitlAgent> {
    public static ExecutorService SHARED_TOOL_POOL = createPool(Runtime.getRuntime().availableProcessors() * 2 + 2,
            Runtime.getRuntime().availableProcessors() * 4 + 2,
            512);

    /**
     * Agent 默认运行期依赖上下文；Session 未指定运行时上下文时使用。
     * 可替换为容器解析实现（如 ContextHitlRuntimeContext）或自定义实现，
     * 并在 Session 级通过 DelegatingHitlRuntimeContext 覆盖部分能力。
     */
    protected HitlRuntimeContext runtimeContext = new DefaultHitlRuntimeContext();

    public static ExecutorService createPool(int coreSize, int maxSize, int queueSize) {
        return new ThreadPoolExecutor(coreSize, maxSize,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueSize),
                Executors.defaultThreadFactory(),
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    /**
     * 解析会话生效的运行期上下文：Session 指定了运行时上下文则优先使用 Session 的，否则使用 Agent 自身的；
     * Agent 自身的运行时上下文为 null 时同步双检懒创建 DefaultHitlRuntimeContext
     */
    public HitlRuntimeContext resolveRuntime(HitlAgentSession session) {
        if (session != null && session.getRuntimeContext() != null) {
            return session.getRuntimeContext();
        }
        if (runtimeContext == null) {
            synchronized (this) {
                if (runtimeContext == null) {
                    runtimeContext = new DefaultHitlRuntimeContext();
                }
            }
        }
        return runtimeContext;
    }

    /**
     * 创建单 Session（不触发推理）
     * <p>
     * 初始化数据面容器：将 request 中的初始消息（过滤 null）作为种子历史写入 session.messageList，
     * request.action 非空时写入 session.activeAction。返回的 Session 用于后续 append / resume / resolveApproval。
     *
     * @param request 初始请求，可为 null
     * @param _ctx    控制面配置，为 null 时使用默认配置
     * @return 新建的会话数据面
     */
    public HitlAgentSession createSession(HitlRequest request, HitlAgentContext _ctx) {
        HitlAgentContext ctx = _ctx == null ? new HitlAgentContext() : _ctx;
        // 新会话接口调用前重置中断开关，避免复用控制面时遗留上一轮中断状态
        ctx.setInterrupt(false);

        HitlAgentSession session = new HitlAgentSession();
        session.setSessionId(HitlAgentSession.newSessionId());
        session.setContext(ctx);

        List<HitlMessage> messages = new ArrayList<>();
        if (request != null && request.getMessageList() != null) {
            for (HitlMessage item : request.getMessageList()) {
                if (item == null) {
                    continue;
                }
                messages.add(item);
            }
        }
        session.setMessageList(new CopyOnWriteArrayList<>(messages));
        session.setToolList(new CopyOnWriteArrayList<>());
        session.setRunStatus(HitlAgentSession.RunStatus.finish);
        if (request != null && request.getAction() != null && !request.getAction().isEmpty()) {
            session.setActiveAction(request.getAction());
        }
        ensureRuntime(session);
        return session;
    }

    /**
     * 统一追加入口：消息入待投递队列，空闲时由当前线程取得单飞锁同步驱动，运行中则只入队立即返回
     * <p>
     * 状态语义：
     * <ul>
     *     <li>空闲态（finish / limited / interrupted / error）：消息入队后当前线程成为驱动者同步执行，直到下一暂停点或 finish</li>
     *     <li>运行态（running）：只入队，由运行中的驱动者在安全边界按 FIFO 投递（插话）</li>
     *     <li>暂停态（approval / summary_done）：带消息的追加只入队不自动续跑；无消息追加（等于 {@link #resume}）才会继续驱动</li>
     * </ul>
     * 追加消息携带的 action 会与该批消息关联，在投递时写入 session.activeAction。
     *
     * @param session 会话数据面，不能为 null
     * @param append  追加请求，可为 null（等价 resume）
     * @return 同一个 session
     */
    public HitlAgentSession append(HitlAgentSession session, HitlRequest append) {
        if (session == null) {
            throw new IllegalArgumentException("session must not be null!");
        }

        List<HitlMessage> incoming = new ArrayList<>();
        String reqAction = append == null ? null : append.getAction();
        if (append != null && append.getMessageList() != null) {
            for (HitlMessage item : append.getMessageList()) {
                if (item == null) {
                    continue;
                }
                incoming.add(item);
            }
        }
        final String action = reqAction;

        boolean needDrive = session.computeResult(s -> {
            ensureRuntime(s);
            if (!incoming.isEmpty()) {
                s.getPendingMessageList().addAll(incoming);
                if (action != null && !action.isEmpty()) {
                    Map<HitlMessage, String> actionMap = s.pendingMessageActionMap();
                    for (HitlMessage item : incoming) {
                        actionMap.put(item, action);
                    }
                }
            }
            if (s.isRunning()) {
                // 运行中：只入队，由运行驱动者在安全边界消费
                return false;
            }
            // 每次空闲态驱动接口调用前重置中断开关，避免上一轮遗留状态影响本次调用
            s.getContext().setInterrupt(false);
            boolean paused = HitlAgentSession.RunStatus.approval.equals(s.getRunStatus())
                    || HitlAgentSession.RunStatus.summary_done.equals(s.getRunStatus());
            if (!incoming.isEmpty() && paused) {
                // 暂停态：追加消息只入队，等待 resolveApproval / resume 显式恢复
                return false;
            }
            s.setRunning(true);
            return true;
        });
        if (!needDrive) {
            return session;
        }
        return drive(session);
    }

    /**
     * 单条消息便捷追加
     *
     * @param session 会话数据面，不能为 null
     * @param message 追加的单条消息，不能为 null
     * @return 同一个 session
     */
    public HitlAgentSession appendMessage(HitlAgentSession session, HitlMessage message) {
        if (session == null) {
            throw new IllegalArgumentException("session must not be null!");
        }
        if (message == null) {
            throw new IllegalArgumentException("message must not be null!");
        }
        HitlRequest request = new HitlRequest();
        request.add(message);
        return append(session, request);
    }

    /**
     * 恢复驱动：等价于 {@code append(session, null)}
     * <p>
     * 用于 approval 决策回填后、summary_done 归档后继续运行，或 finish 后继续消化队列。
     *
     * @param session 会话数据面，不能为 null
     * @return 同一个 session
     */
    public HitlAgentSession resume(HitlAgentSession session) {
        if (session == null) {
            throw new IllegalArgumentException("session must not be null!");
        }
        return append(session, null);
    }

    /**
     * 审批回填：写入 session.toolCallApprovalList 后自动 resume
     * <p>
     * approvals 中被保留的拒绝项（reject=true）生效，其余放行；传入空列表表示全部批准。
     * 仅复制 id / reject / rejectReason，不持有外部对象引用。
     *
     * @param session   会话数据面，不能为 null
     * @param approvals 审批决策列表，可为 null 或空（均视为全部批准）
     * @return 同一个 session
     */
    public HitlAgentSession resolveApproval(HitlAgentSession session, List<HitlToolCallApproval> approvals) {
        if (session == null) {
            throw new IllegalArgumentException("session must not be null!");
        }

        List<HitlToolCallApproval> approvalList = new ArrayList<>();
        if (approvals != null) {
            for (HitlToolCallApproval item : approvals) {
                if (item == null) {
                    continue;
                }
                HitlToolCallApproval copy = new HitlToolCallApproval();
                copy.setId(item.getId());
                copy.setReject(item.isReject());
                copy.setRejectReason(item.getRejectReason());
                approvalList.add(copy);
            }
        }
        session.compute(s -> {
            ensureRuntime(s);
            s.setToolCallApprovalList(approvalList);
        });
        return resume(session);
    }

    /**
     * 一次性阻塞调用：createSession + append
     * <p>
     * 用于后端自动化调用（如 AiService 代理）；若会话暂停在 approval / summary_done，同样会同步返回该暂停状态
     * （开启 {@link HitlAgentContext#setEnableAutoContinueSummary(boolean)} 时 summary_done 会自动继续，不会暂停返回）。
     * 请求中无有效消息时不触发推理：仅初始化会话，并在 request.action 非空时写入 session.activeAction。
     *
     * @param request 请求消息，可为 null
     * @param _ctx    控制面配置，可为 null
     * @return 运行至暂停点或 finish 的会话数据面
     */
    public HitlAgentSession complete(HitlRequest request, HitlAgentContext _ctx) {
        HitlRequest req = request == null ? new HitlRequest() : request;
        if (!hasValidMessage(req)) {
            // 无有效消息：不触发推理；createSession 会写入 request.action（如有）
            return createSession(req, _ctx);
        }
        HitlAgentSession session = createSession(new HitlRequest(), _ctx);
        return append(session, req);
    }

    /**
     * 一次性阻塞调用，并在会话总结完成后自动继续运行（自动化场景便捷入口）
     * <p>
     * 等价于使用默认控制面并开启自动继续总结开关后调用 {@link #complete(HitlRequest, HitlAgentContext)}：
     * 历史压缩总结完成并重组后不再暂停在 {@code summary_done}，而是直接以重组后的历史继续下一轮推理；
     * 线程中断、工具审批暂停（{@code interrupted} / {@code approval}）以及限额、异常仍然会停止驱动。
     *
     * @param request 请求消息，可为 null
     * @return 运行至审批/中断/限额/异常或 finish 的会话数据面
     */
    public HitlAgentSession completeAutoContinue(HitlRequest request) {
        return completeAutoContinue(request, new HitlAgentContext());
    }

    /**
     * 带控制面配置的自动继续总结调用入口
     * <p>
     * 将传入控制面的自动继续总结开关置为开启后执行 {@link #complete(HitlRequest, HitlAgentContext)}；
     * 除总结自动继续外，其余配置（审批策略、结构化输出、限额等）与中断/审批暂停语义保持不变。
     *
     * @param request 请求消息，可为 null
     * @param _ctx    控制面配置，可为 null（null 时使用默认配置）；非 null 时会在原实例上开启自动继续总结开关
     * @return 运行至审批/中断/限额/异常或 finish 的会话数据面
     */
    public HitlAgentSession completeAutoContinue(HitlRequest request, HitlAgentContext _ctx) {
        HitlAgentContext ctx = _ctx == null ? new HitlAgentContext() : _ctx;
        ctx.setEnableAutoContinueSummary(true);
        return complete(request, ctx);
    }

    /**
     * 判断请求中是否存在非 null 消息
     */
    protected boolean hasValidMessage(HitlRequest request) {
        if (request == null || request.getMessageList() == null) {
            return false;
        }
        for (HitlMessage item : request.getMessageList()) {
            if (item != null) {
                return true;
            }
        }
        return false;
    }

    // ///////////////////////////////////////////////
    // 驱动循环

    /**
     * 单飞驱动：只在当前线程尚未被其他驱动者占用（running 判定与置位在锁内完成）时调用
     */
    protected HitlAgentSession drive(HitlAgentSession session) {
        try {
            ensureRuntime(session);
            updateRunStatus(session, HitlAgentSession.RunStatus.running);
            while (true) {
                runGenerateLoop(session);
                boolean next = session.computeResult(s -> {
                    String status = s.getRunStatus();
                    boolean paused = HitlAgentSession.RunStatus.approval.equals(status)
                            || HitlAgentSession.RunStatus.summary_done.equals(status);
                    if (paused) {
                        // 暂停态：保留 activeAction（总结独占序列等），等待外部决策显式恢复
                        s.setRunning(false);
                        return false;
                    }
                    boolean terminated = HitlAgentSession.RunStatus.limited.equals(status)
                            || HitlAgentSession.RunStatus.interrupted.equals(status)
                            || HitlAgentSession.RunStatus.error.equals(status);
                    if (terminated) {
                        s.setActiveAction(null);
                        s.setRunning(false);
                        return false;
                    }
                    // status == finish：清空 action，若结束瞬间有插话入队则继续驱动
                    if (status == null || HitlAgentSession.RunStatus.finish.equals(status)) {
                        s.setActiveAction(null);
                        List<HitlMessage> pending = s.getPendingMessageList();
                        if (pending == null || pending.isEmpty()) {
                            s.setRunning(false);
                            return false;
                        }
                        // 队列非空：继续下一轮驱动
                        return true;
                    }
                    // 其他未知状态按终止处理，避免死循环
                    s.setActiveAction(null);
                    s.setRunning(false);
                    return false;
                });
                if (!next) {
                    return session;
                }
            }
        } catch (Throwable e) {
            if (isInterrupted(session)) {
                // 取消/线程中断触发的异常（如工具等待中断）按中断退出处理，而非异常
                session.compute(s -> {
                    s.setActiveAction(null);
                    s.setRunStatus(HitlAgentSession.RunStatus.interrupted);
                    s.setRunning(false);
                });
                HitlEventEmitter.emit(session, HitlAgentEventType.ACTION_RUN_STATUS,
                        HitlAgentSession.RunStatus.interrupted);
                return session;
            }
            String errorMessage = e.getClass().getName() + ": " + e.getMessage();
            // 状态迁移与 running 复位放在同一锁块内，避免 error 窗口内 append 仅入队却无人驱动的丢失唤醒
            session.compute(s -> {
                s.setErrorMessage(errorMessage);
                s.setActiveAction(null);
                s.setRunStatus(HitlAgentSession.RunStatus.error);
                s.setRunning(false);
            });
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_ERROR, errorMessage);
            HitlEventEmitter.emit(session, HitlAgentEventType.ACTION_RUN_STATUS,
                    HitlAgentSession.RunStatus.error);
            return session;
        } finally {
            session.compute(s -> s.setRunning(false));
        }
    }

    /**
     * ReAct 循环：执行单轮推理并根据结果决定继续、暂停或结束
     */
    protected void runGenerateLoop(HitlAgentSession session) {
        HitlAgentContext ctx = session.getContext();
        HitlHistoryCompactor historyCompactor = new HitlHistoryCompactor(this);
        while (true) {
            // 外部线程或控制面中断开关触发中断，退出并发射 interrupted 状态事件
            if (isInterrupted(session)) {
                updateRunStatus(session, HitlAgentSession.RunStatus.interrupted);
                return;
            }
            // 推理次数达到限制，退出
            if (ctx.getMaxInferCount() >= 0
                    && session.getCurrentInferCount() >= ctx.getMaxInferCount()) {
                updateRunStatus(session, HitlAgentSession.RunStatus.limited);
                return;
            }
            // 工具调用次数达到限制，退出
            if (ctx.getMaxToolCallCount() >= 0
                    && session.getCurrentToolCallCount() >= ctx.getMaxToolCallCount()) {
                updateRunStatus(session, HitlAgentSession.RunStatus.limited);
                return;
            }
            // 增加推理次数并执行单轮推理
            session.setCurrentInferCount(session.getCurrentInferCount() + 1);
            inferRound(session);

            // 推理期间触发中断时立即退出，不继续后续审批/总结/完成判定
            if (isInterrupted(session)) {
                updateRunStatus(session, HitlAgentSession.RunStatus.interrupted);
                return;
            }

            // 工具调用次数再次检查
            if (ctx.getMaxToolCallCount() >= 0
                    && session.getCurrentToolCallCount() >= ctx.getMaxToolCallCount()) {
                updateRunStatus(session, HitlAgentSession.RunStatus.limited);
                return;
            }

            HitlMessage last = session.last();
            if (last == null) {
                updateRunStatus(session, HitlAgentSession.RunStatus.finish);
                return;
            }
            AiMessage msg = last.toAiMessage();

            // 拦截上下文总结的结果，然后进行结果通知
            if (historyCompactor.resolvedSummaryResult(session)) {
                if (ctx.isEnableAutoContinueSummary()) {
                    // 自动化场景：总结完成且历史已重组，不进入 summary_done 暂停，直接继续下一轮推理；
                    // 中断、审批与限额检查仍在后续轮次顶部/审批门正常生效
                    HitlEventEmitter.emit(session, HitlAgentEventType.ACTION_SUMMARY_DONE, last);
                    continue;
                }
                session.setRunStatus(HitlAgentSession.RunStatus.summary_done);
                HitlEventEmitter.emit(session, HitlAgentEventType.ACTION_SUMMARY_DONE, last);
                HitlEventEmitter.emit(session, HitlAgentEventType.ACTION_RUN_STATUS,
                        HitlAgentSession.RunStatus.summary_done);
                return;
            }

            // 上下文压缩与截断，命中时本轮结束后继续循环
            boolean hasCompressed = historyCompactor.truncateOrCompressMessageList(session);

            // 处理工具调用授权
            if (msg instanceof AssistantMessage) {
                AssistantMessage assistantMsg = (AssistantMessage) msg;
                List<ToolCallRequest> toolCalls = assistantMsg.getToolCallRequestList();
                if (toolCalls != null && !toolCalls.isEmpty()) {
                    boolean needApproval = onToolCallsApproval(toolCalls, session);
                    if (needApproval) {
                        session.setRunStatus(HitlAgentSession.RunStatus.approval);
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("toolCalls", new ArrayList<>(toolCalls));
                        data.put("approvals", new ArrayList<>(session.getToolCallApprovalList()));
                        HitlEventEmitter.emit(session, HitlAgentEventType.ACTION_APPROVAL_REQUIRED, data);
                        HitlEventEmitter.emit(session, HitlAgentEventType.ACTION_RUN_STATUS,
                                HitlAgentSession.RunStatus.approval);
                        return;
                    }
                }
            }

            if (hasCompressed) {
                // 发生了压缩截断，但没有工具审批，继续循环
                continue;
            }

            boolean isFinish = false;
            if (msg instanceof AssistantMessage) {
                AssistantMessage assistantMsg = (AssistantMessage) msg;
                List<ToolCallRequest> toolCalls = assistantMsg.getToolCallRequestList();
                if (toolCalls == null || toolCalls.isEmpty()) {
                    isFinish = true;
                }
            }

            // 检查是否需要结构化输出，命中则内部续跑
            if (isFinish && handleStructureResult(session)) {
                continue;
            }

            if (isFinish) {
                updateRunStatus(session, HitlAgentSession.RunStatus.finish);
                return;
            }
        }
    }

    /**
     * 判断是否触发中断：线程中断标志或控制面中断开关为 true
     */
    protected boolean isInterrupted(HitlAgentSession session) {
        if (Thread.currentThread().isInterrupted()) {
            return true;
        }
        HitlAgentContext ctx = session == null ? null : session.getContext();
        return ctx != null && ctx.isInterrupt();
    }

    /**
     * 单轮推理流水线（不承担审批门与循环；对外统一经 append / resume 驱动）
     * <p>
     * 顺序：轮首安全边界投递插话 → 上下文注入（技能/工具/RAG）→ 执行历史末条工具调用 → 回收 →
     * 工具执行后安全边界投递插话 → system 合并 → 工具快照 → 模型推理 → 发射事件 → 清空单轮审批表/预执行表。
     */
    protected void inferRound(HitlAgentSession session) {
        HitlAgentContext ctx = session.getContext();
        ensureRuntime(session);

        AiRequest modelReq = new AiRequest();
        modelReq.setMessageList(new CopyOnWriteArrayList<>());
        modelReq.setToolList(new CopyOnWriteArrayList<>());

        // 注入工具调用线程上下文
        prefillToolCallContextHolder(session, modelReq);

        // 轮首安全边界：投递待处理消息（早于技能/工具/RAG 推荐与消息转换）
        HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_PROGRESS, "准备上下文...");
        drainPendingMessages(session, null);

        // 消息转换（跳过无法转换的项）
        for (HitlMessage item : session.getMessageList()) {
            if (item == null) {
                continue;
            }
            AiMessage msg = item.toAiMessage();
            if (msg == null) {
                continue;
            }
            modelReq.getMessageList().add(msg);
        }

        // 技能 / 工具 / 主动 RAG 上下文注入
        new HitlContextInjector(this).inject(session, modelReq);

        // 执行历史末条 assistant(tool_calls) 对应的工具调用
        new HitlToolCallExecutor(this).execute(session, modelReq);

        // 回收工具调用相关上下文（发射 echo_recycle_map）
        new HitlHistoryCompactor(this).recycleToolMessage(session, modelReq);

        // 工具执行后安全边界：投递待处理消息（回收之后、system 合并/模型调用之前）
        drainPendingMessages(session, modelReq);

        // system 消息合并置顶
        HitlHistoryCompactor.mergeTopSystemMessage(modelReq.getMessageList(), ctx);

        // 暴露给模型的工具快照（不含结构化临时工具）
        session.setToolList(new CopyOnWriteArrayList<>(modelReq.getToolList()));

        // 结构化输出时，额外注入结果工具
        ToolRawDefinition structureResultTool = session.getStructureResultTool();
        if (structureResultTool != null) {
            modelReq.getToolList().add(structureResultTool);
        }

        // 可选回显模型请求载荷
        if (ctx.isEnableEchoRequestPayload()) {
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_REQUEST_PAYLOAD, modelReq);
        }

        HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_PROGRESS, "模型推理中...");
        // 模型为 StreamAiModel 时内部走流式并实时发射打字机增量事件，否则走阻塞生成
        AssistantMessage resp = new HitlModelInvoker(this).invoke(session, modelReq);
        if (resp == null) {
            throw new IllegalStateException("model generate result is null!");
        }

        // 转换结果并写入历史
        modelReq.getMessageList().add(resp);
        HitlMessage hitlAssistant = HitlMessage.fromAiMessage(resp);
        session.getMessageList().add(hitlAssistant);
        HitlEventEmitter.emit(session, HitlAgentEventType.ASSISTANT, hitlAssistant);
        List<ToolCallRequest> toolCalls = resp.getToolCallRequestList();
        if (toolCalls != null) {
            for (ToolCallRequest call : toolCalls) {
                if (call == null) {
                    continue;
                }
                HitlEventEmitter.emit(session, HitlAgentEventType.REQUEST_TOOL, call);
            }
        }
        HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_PROGRESS, "推理完成");

        // 单轮状态重置：审批表与预执行表只活一轮（清空内容，保留容器实例）
        if (session.getToolCallApprovalList() != null) {
            session.getToolCallApprovalList().clear();
        }
        if (session.getToolPreCalledResultList() != null) {
            session.getToolPreCalledResultList().clear();
        }
    }

    // ///////////////////////////////////////////////
    // 待投递队列与安全边界

    /**
     * 判断历史是否处于插话安全边界：
     * 最后一条标准消息不能是带 tool_calls 的 assistant（保证 assistant(tool_calls) 后紧跟同序 tool 消息）
     */
    protected boolean isInterjectSafeBoundary(List<HitlMessage> messageList) {
        HitlMessage lastStd = HitlContextInjector.findLastStdMessage(messageList);
        if (lastStd == null) {
            return true;
        }
        if (!HitlMessage.Type.assistant.equals(lastStd.getType())) {
            return true;
        }
        AiMessage aiMsg = lastStd.toAiMessage();
        if (aiMsg instanceof AssistantMessage) {
            List<ToolCallRequest> calls = ((AssistantMessage) aiMsg).getToolCallRequestList();
            return calls == null || calls.isEmpty();
        }
        return true;
    }

    /**
     * 判断当前是否处于总结独占轮：总结轮期间不投递插话
     */
    protected boolean isSummaryExclusive(HitlAgentSession session) {
        if (HitlRequest.Action.summary.equals(session.getActiveAction())) {
            return true;
        }
        List<HitlMessage> messageList = session.getMessageList();
        if (messageList == null) {
            return false;
        }
        for (HitlMessage item : messageList) {
            if (item != null && HitlMessage.Type.summary.equals(item.getType())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 在安全边界按 FIFO 一次性投递全部待处理消息
     * <p>
     * 每条消息先发射 echo_interject 回显，再写入 session.messageList 与当前模型请求消息列表；
     * 若该消息关联了 action，则写入 session.activeAction。
     */
    protected void drainPendingMessages(HitlAgentSession session, AiRequest modelReq) {
        List<HitlMessage> pending = session.getPendingMessageList();
        if (pending == null || pending.isEmpty()) {
            return;
        }
        if (isSummaryExclusive(session)) {
            return;
        }
        if (!isInterjectSafeBoundary(session.getMessageList())) {
            return;
        }

        List<HitlMessage> deliverList = session.computeResult(s -> {
            List<HitlMessage> list = s.getPendingMessageList();
            if (list == null || list.isEmpty()) {
                return null;
            }
            List<HitlMessage> ret = new ArrayList<>(list);
            list.clear();
            return ret;
        });
        if (deliverList == null || deliverList.isEmpty()) {
            return;
        }

        Map<HitlMessage, String> actionMap = session.pendingMessageActionMap();
        for (HitlMessage msg : deliverList) {
            if (msg == null) {
                continue;
            }
            // 先回显后写入历史
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_INTERJECT, msg);
            session.getMessageList().add(msg);
            if (modelReq != null && modelReq.getMessageList() != null) {
                AiMessage aiMsg = msg.toAiMessage();
                if (aiMsg != null) {
                    modelReq.getMessageList().add(aiMsg);
                }
            }
            String action = session.computeResult(s -> actionMap.remove(msg));
            if (action != null && !action.isEmpty()) {
                session.setActiveAction(action);
            }
        }
    }

    // ///////////////////////////////////////////////
    // 审批与结构化输出

    private static final HitlToolCallApprovalStrategy DEFAULT_APPROVAL_STRATEGY =
            new AnyTagAllowHitlToolCallApprovalStrategy(Collections.singletonList(AiTags.AUTO_VALUE));

    protected HitlToolCallApprovalStrategy getToolCallApprovalStrategy(HitlAgentContext ctx) {
        HitlToolCallApprovalStrategy approvalStrategy = ctx.getToolCallApprovalStrategy();
        if (approvalStrategy == null) {
            approvalStrategy = DEFAULT_APPROVAL_STRATEGY;
        }
        return approvalStrategy;
    }

    /**
     * 工具调用审批判定：预置全量审批表（需审批 reject=true，无需审批 reject=false），返回本轮是否暂停等待审批
     */
    protected boolean onToolCallsApproval(List<ToolCallRequest> toolCalls, HitlAgentSession session) {
        HitlAgentContext ctx = session.getContext();
        session.setToolCallApprovalList(new ArrayList<>());

        HitlToolCallApprovalStrategy approvalStrategy = getToolCallApprovalStrategy(ctx);

        Map<String, ToolDefinition> tools = new HashMap<>();
        ToolManager toolManager = resolveRuntime(session).toolManager();
        if (toolManager != null) {
            List<ToolDefinition> list = toolManager.listTools();
            if (list != null) {
                for (ToolDefinition def : list) {
                    if (def != null) {
                        tools.put(def.getName(), def);
                    }
                }
            }
        }

        boolean requireApproval = false;
        for (ToolCallRequest toolCall : toolCalls) {
            if (toolCall == null) {
                continue;
            }
            ToolDefinition def = tools.get(toolCall.getName());
            boolean needApproval = approvalStrategy.needApproval(toolCall, def, ctx);
            if (needApproval) {
                requireApproval = true;
            }
            HitlToolCallApproval approval = new HitlToolCallApproval();
            approval.setId(toolCall.getId());
            approval.setReject(needApproval); // 需要审批，默认就拒绝
            approval.setRejectReason(null);
            session.getToolCallApprovalList().add(approval);
        }
        return requireApproval;
    }

    /**
     * 检查是否需要结构化输出：若已启用且尚未得到结果，注入结果存储指令与临时工具
     *
     * @return true 表示已注入指令，需要继续循环让模型调用结果工具
     */
    protected boolean handleStructureResult(HitlAgentSession session) {
        HitlAgentContext ctx = session.getContext();
        if (!ctx.isEnableStructureResult()) {
            return false;
        }
        if (session.getStructureResult() != null) {
            return false;
        }
        Class<?> resultType = ctx.getStructureResultType();
        if (resultType == null) {
            return false;
        }
        ToolRawDefinition resultTool = session.getStructureResultTool();
        if (resultTool != null) {
            // 判断类型是否正确，不正确则需要重建工具
            IMethod bindMethod = resultTool.getBindMethod();
            Class<?>[] parameterTypes = bindMethod == null ? null : bindMethod.getParameterTypes();
            if (parameterTypes == null || parameterTypes.length < 1 || !resultType.equals(parameterTypes[0])) {
                resultTool = null;
            }
        }
        if (resultTool == null) {
            resultTool = makeStructureResultTool(null, null, resultType, args -> {
                HitlStructureResult res = new HitlStructureResult();
                res.setData(args[0]);
                res.setSuccess(args[1] == null ? false : (Boolean) args[1]);
                res.setMessage((String) args[2]);
                session.setStructureResult(res);
            });
        }
        session.setStructureResultTool(resultTool);

        String content = "please call tool `" + resultTool.getName() + "` to store final result.";
        session.getMessageList().add(HitlMessage.fromAiMessage(new UserMessage(content)));
        return true;
    }

    /**
     * 构造结构化结果存储用的临时工具定义
     *
     * @param _name          工具名前缀，为空时使用 {@code result_store}
     * @param _description   工具描述，为空时使用 {@code store result}
     * @param resultType     结果数据类型，用作 {@code data} 参数的 JSON Schema 类型
     * @param resultConsumer 调用回调，入参依次为工具参数 {@code data / success / message}
     * @return 工具原始定义（名称为 {@code 前缀_uuid}，标签包含 {@link AiTags#AUTO_VALUE}）
     */
    public static ToolRawDefinition makeStructureResultTool(String _name, String _description, Class<?> resultType, Consumer<Object[]> resultConsumer) {
        String name = ((_name == null || _name.isEmpty()) ? "result_store" : _name) + "_" + UUID.randomUUID().toString().replace("-", "").toLowerCase();
        String description = (_description == null || _description.isEmpty()) ? "store result" : _description;
        JsonSchemaMethod method = new JsonSchemaMethod().toMutator()
                .apply(e -> {
                    e.setName(name);
                    e.setDescription(description + "\n Note: Save the result even if retrieval fails.");
                    e.addParameter(new JsonSchemaParameter().toMutator()
                            .apply(t -> {
                                t.setName("data");
                                t.setDescription("result object if success is true");
                                t.setRequired(false);
                                t.setType(resultType);
                            })
                            .done());
                    e.addParameter(new JsonSchemaParameter().toMutator()
                            .apply(t -> {
                                t.setName("success");
                                t.setDescription("got result state");
                                t.setRequired(true);
                                t.setType(Boolean.class);
                            })
                            .done());
                    e.addParameter(new JsonSchemaParameter().toMutator()
                            .apply(t -> {
                                t.setName("message");
                                t.setDescription("got result error message if when success is false");
                                t.setRequired(false);
                                t.setType(String.class);
                            })
                            .done());
                }).done();
        List<String> parameterNames = new ArrayList<>();
        FunctionJsonSchema schema = JsonSchema.getFunctionJsonSchema(null, method, parameterNames);

        ToolRawDefinition def = new ToolRawDefinition();
        def.setJsonSchema(schema);
        def.setName(schema.getName());
        def.setDescription(schema.getDescription());
        def.setParameterNames(parameterNames);
        def.setTags(new HashSet<>(Collections.singletonList(AiTags.AUTO_VALUE)));

        IMethod bindMethod = new IMethod() {

            @Override
            public Object invoke(Object ivkObj, Object... args) throws Throwable {
                resultConsumer.accept(args);
                return "result has stored.";
            }

            @Override
            public String getName() {
                return method.getName();
            }

            @Override
            public Class<?> getDeclaringClass() {
                return IMethod.class;
            }

            @Override
            public int getModifiers() {
                return Modifier.PUBLIC | Modifier.STATIC;
            }

            @Override
            public Class<?> getReturnType() {
                return String.class;
            }

            @Override
            public Class<?>[] getParameterTypes() {
                List<JsonSchemaParameter> parameters = method.getParameters();
                Class<?>[] ret = new Class[parameters.size()];
                for (int i = 0; i < parameters.size(); i++) {
                    JsonSchemaParameter parameter = parameters.get(i);
                    Type type = parameter.getType();
                    ret[i] = TypeToken.rawType(type);
                }
                return ret;
            }
        };

        def.setBindTarget(null);
        def.setBindClass(bindMethod.getDeclaringClass());
        def.setBindMethod(bindMethod);

        return def;
    }

    // ///////////////////////////////////////////////
    // 运行时支撑

    public static final String HOLDER_KEY_REQUEST = "request";
    public static final String HOLDER_KEY_CTX = "ctx";
    public static final String HOLDER_KEY_MODEL_REQ = "modelReq";
    public static final String HOLDER_KEY_SESSION = "session";

    /**
     * 注入工具调用线程上下文（工具执行线程通过 copyOf 获取副本）
     */
    protected void prefillToolCallContextHolder(HitlAgentSession session, AiRequest modelReq) {
        HitlRequest requestView = new HitlRequest();
        requestView.setMessageList(new ArrayList<>(session.getMessageList()));
        ToolCallContextHolder.put(HOLDER_KEY_REQUEST, requestView);
        ToolCallContextHolder.put(HOLDER_KEY_CTX, session.getContext());
        ToolCallContextHolder.put(HOLDER_KEY_MODEL_REQ, modelReq);
        ToolCallContextHolder.put(HOLDER_KEY_SESSION, session);
    }

    /**
     * 统一状态迁移：设置 runStatus 并发射 action_run_status
     */
    protected void updateRunStatus(HitlAgentSession session, String status) {
        session.setRunStatus(status);
        HitlEventEmitter.emit(session, HitlAgentEventType.ACTION_RUN_STATUS, status);
    }

    /**
     * 懒初始化会话运行时容器，保证驱动期间容器类型与空值安全
     */
    protected void ensureRuntime(HitlAgentSession session) {
        if (session == null) {
            throw new IllegalArgumentException("session must not be null!");
        }
        if (session.getContext() == null) {
            session.setContext(new HitlAgentContext());
        }
        if (!(session.getMessageList() instanceof CopyOnWriteArrayList)) {
            List<HitlMessage> messages = new ArrayList<>();
            if (session.getMessageList() != null) {
                for (HitlMessage item : session.getMessageList()) {
                    if (item != null) {
                        messages.add(item);
                    }
                }
            }
            session.setMessageList(new CopyOnWriteArrayList<>(messages));
        }
        if (session.getContext().isEnableKeepHistoryList()) {
            if (!(session.getHistoryList() instanceof CopyOnWriteArrayList)) {
                List<HitlMessage> history = session.getHistoryList();
                session.setHistoryList(new CopyOnWriteArrayList<>(history == null ? new ArrayList<>() : history));
            }
        } else if (session.getHistoryList() != null) {
            // 关闭保留历史归档时释放已有归档，后续截断/总结不再写入
            session.setHistoryList(null);
        }
        if (!(session.getToolList() instanceof CopyOnWriteArrayList)) {
            List<ToolDefinition> tools = session.getToolList();
            session.setToolList(new CopyOnWriteArrayList<>(tools == null ? new ArrayList<>() : tools));
        }
        if (!(session.getPendingMessageList() instanceof CopyOnWriteArrayList)) {
            List<HitlMessage> pending = session.getPendingMessageList();
            session.setPendingMessageList(new CopyOnWriteArrayList<>(pending == null ? new ArrayList<>() : pending));
        }
        if (session.getLruToolNames() == null) {
            session.setLruToolNames(new ArrayList<>());
        }
        if (session.getToolCallCountMap() == null) {
            session.setToolCallCountMap(new ConcurrentHashMap<>());
        }
        if (session.getToolFailureCountMap() == null) {
            session.setToolFailureCountMap(new ConcurrentHashMap<>());
        }
        normalizeRecycleMap(session);
        // 触发会话互斥锁懒创建，确保后续加锁使用稳定实例
        session.compute(s -> {
        });
        session.eventConsumers();
        session.pendingMessageActionMap();
    }

    /**
     * 归一化回收映射：保证为 ConcurrentHashMap 且不含 null key/value
     */
    protected void normalizeRecycleMap(HitlAgentSession session) {
        Map<String, String> map = session.getRecycleMap();
        if (map == null) {
            session.setRecycleMap(new ConcurrentHashMap<>());
            return;
        }
        if (map instanceof ConcurrentHashMap) {
            return;
        }
        Map<String, String> normalized = new ConcurrentHashMap<>();
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            normalized.put(entry.getKey(), entry.getValue());
        }
        session.setRecycleMap(normalized);
    }

}
