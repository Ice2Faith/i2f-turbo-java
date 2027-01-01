package i2f.ai.std.agent;

import i2f.ai.std.agent.event.HitlAgentEventType;
import i2f.ai.std.agent.internal.*;
import i2f.ai.std.agent.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.plugin.HitlPipeline;
import i2f.ai.std.agent.plugin.HitlPluginRegistry;
import i2f.ai.std.agent.plugin.HitlTurnContext;
import i2f.ai.std.agent.plugin.message.HitlMessageStage;
import i2f.ai.std.agent.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.runtime.impl.DefaultHitlRuntimeContext;
import i2f.ai.std.agent.tool.HitlToolCallApproval;
import i2f.ai.std.agent.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.agent.tool.impl.AnyTagAllowHitlToolCallApprovalStrategy;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.*;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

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

    /**
     * Agent 级编程式插件注册表（合并优先级高于容器插件、低于 Session 级插件）
     */
    protected HitlPluginRegistry plugins = HitlPluginRegistry.empty();

    public static ExecutorService createPool(int coreSize, int maxSize, int queueSize) {
        return new ThreadPoolExecutor(coreSize, maxSize,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueSize),
                Executors.defaultThreadFactory(),
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    /**
     * 编程式设置 Agent 级插件注册表（覆盖式，返回当前 Agent 便于链式）
     */
    public HitlAgent plugins(HitlPluginRegistry plugins) {
        this.plugins = plugins == null ? HitlPluginRegistry.empty() : plugins;
        return this;
    }

    /**
     * 编程式设置 Agent 级插件（覆盖式，返回当前 Agent 便于链式）
     */
    public HitlAgent plugins(HitlAgentPlugin... plugins) {
        return plugins(HitlPluginRegistry.of(plugins));
    }

    /**
     * 编程式追加 Agent 级插件（按 name 合并，同名后者覆盖前者，返回当前 Agent 便于链式）
     */
    public HitlAgent addPlugin(HitlAgentPlugin... plugins) {
        HitlPluginRegistry current = this.plugins == null ? HitlPluginRegistry.empty() : this.plugins;
        this.plugins = HitlPluginRegistry.merge(current, HitlPluginRegistry.of(plugins));
        return this;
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
        if (!incoming.isEmpty()) {
            // 入队后触发 APPEND_ENQUEUED 阶段钩子（观察 / 规范化）
            HitlTurnContext turn = createTurnContext(session);
            for (HitlMessage item : incoming) {
                fireMessageStage(session, turn, HitlMessageStage.APPEND_ENQUEUED, item);
            }
        }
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
            // 每次驱动前重建插件管线快照，保证容器插件与运行时上下文变化生效
            session.setPluginPipelineDirty(true);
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
            // 增加推理次数并执行单轮推理（每轮创建一次插件上下文，单轮内管线快照不变）
            session.setCurrentInferCount(session.getCurrentInferCount() + 1);
            HitlTurnContext turn = createTurnContext(session);
            inferRound(session, turn);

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
            AiMessage msg = toAiMessage(session, last);

            // 拦截上下文总结的结果，然后进行结果通知
            if (historyCompactor.resolvedSummaryResult(session, turn)) {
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

            // 上下文压缩与截断：策略产出决策，引擎统一应用与归档
            boolean hasCompressed = applyHistoryCompress(session, turn);

            // 处理工具调用授权
            if (msg instanceof AssistantMessage) {
                msg = applyToolCallApprovalGate(session, turn, last);
                if (HitlAgentSession.RunStatus.approval.equals(session.getRunStatus())) {
                    return;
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
     * 工具调用审批门：触发 TOOL_REQUESTS_PARSED 阶段钩子（允许改写调用列表），
     * 按管线审批策略判定是否进入 approval 暂停态并发射审批事件
     *
     * @return 重新读取后的助手消息（阶段钩子可能改写调用列表）
     */
    protected AiMessage applyToolCallApprovalGate(HitlAgentSession session, HitlTurnContext turn, HitlMessage last) {
        AiMessage msg = toAiMessage(session, last);
        if (!(msg instanceof AssistantMessage)) {
            return msg;
        }
        AssistantMessage assistantMsg = (AssistantMessage) msg;
        List<ToolCallRequest> toolCalls = assistantMsg.getToolCallRequestList();
        if (toolCalls == null || toolCalls.isEmpty()) {
            return msg;
        }
        fireMessageStage(session, turn, HitlMessageStage.TOOL_REQUESTS_PARSED, last);
        // 阶段钩子可能改写调用列表，重新读取
        AiMessage reread = toAiMessage(session, last);
        if (reread instanceof AssistantMessage) {
            msg = reread;
            assistantMsg = (AssistantMessage) reread;
            toolCalls = assistantMsg.getToolCallRequestList();
        }
        if (toolCalls == null || toolCalls.isEmpty()) {
            return msg;
        }
        boolean needApproval = onToolCallsApproval(toolCalls, session, turn);
        if (!needApproval) {
            return msg;
        }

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

        AiRequest req = turn.getModelReq();
        Map<String, ToolDefinition> emitedToolsMap = new HashMap<>();
        if (req != null) {
            List<ToolDefinition> toolList = req.getToolList();
            if (toolList != null) {
                for (ToolDefinition def : toolList) {
                    if (def != null) {
                        emitedToolsMap.put(def.getName(), def);
                    }
                }
            }
        }

        // 边界情况，本次推理未暴露给模型，但是历史暴露过，从而引发模型直接调用的情况
        // 这时候，需要补充发送工具定义事件，配合给UI审批时显示
        for (ToolCallRequest call : toolCalls) {
            String name = call.getName();
            ToolDefinition def = tools.get(name);
            if (def != null && !emitedToolsMap.containsKey(name)) {
                HitlEventEmitter.emit(session, HitlAgentEventType.DEFINITION_TOOL, def);
            }
        }

        session.setRunStatus(HitlAgentSession.RunStatus.approval);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("toolCalls", new ArrayList<>(toolCalls));
        data.put("approvals", new ArrayList<>(session.getToolCallApprovalList()));
        HitlEventEmitter.emit(session, HitlAgentEventType.ACTION_APPROVAL_REQUIRED, data);
        HitlEventEmitter.emit(session, HitlAgentEventType.ACTION_RUN_STATUS,
                HitlAgentSession.RunStatus.approval);
        return msg;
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
     * 单轮推理流水线（兼容入口，不承担审批门与循环；对外统一经 append / resume 驱动）
     */
    protected void inferRound(HitlAgentSession session) {
        inferRound(session, createTurnContext(session));
    }

    /**
     * 单轮推理流水线（不承担审批门与循环；对外统一经 append / resume 驱动）
     * <p>
     * 顺序：轮首安全边界投递插话 → 消息转换（阶段钩子 + 编解码器）→ 提示词/工具阶段插件装配 →
     * 执行历史末条工具调用 → 回收 → 工具执行后安全边界投递插话 → system 合并 → 工具快照 →
     * 回显 LRU 工具名列表（{@code enableTools && enableLruTools}，模型调用前一步最终确定）→
     * 模型推理（含模型钩子与环绕链）→ 发射事件 → 阶段钩子 → 清空单轮审批表/预执行表。
     */
    protected void inferRound(HitlAgentSession session, HitlTurnContext turn) {
        HitlAgentContext ctx = session.getContext();
        ensureRuntime(session);
        if (turn == null) {
            turn = createTurnContext(session);
        }
        turn.setSession(session);
        turn.setAgentContext(ctx);
        turn.setRuntime(resolveRuntime(session));
        turn.setPipeline(ensurePluginPipeline(session));

        AiRequest modelReq = new AiRequest();
        modelReq.setMessageList(new CopyOnWriteArrayList<>());
        modelReq.setToolList(new CopyOnWriteArrayList<>());
        turn.setModelReq(modelReq);

        // 注入工具调用线程上下文
        prefillToolCallContextHolder(session, modelReq);

        // 轮首安全边界：投递待处理消息（早于技能/工具/RAG 推荐与消息转换）
        HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_PROGRESS, "准备上下文...");
        drainPendingMessages(session, null, turn);

        // 消息转换（跳过无法转换的项）
        for (HitlMessage item : session.getMessageList()) {
            if (item == null) {
                continue;
            }
            fireMessageStage(session, turn, HitlMessageStage.HISTORY_READY, item);
            AiMessage msg = toAiMessage(session, item);
            if (msg == null) {
                continue;
            }
            modelReq.getMessageList().add(msg);
        }

        // 提示词与工具阶段插件装配（技能 / 工具 / 主动 RAG / 自定义提示词）
        applyPromptContributors(session, turn);
        applyToolStage(session, turn);

        // 执行历史末条 assistant(tool_calls) 对应的工具调用
        new HitlToolCallExecutor(this).execute(session, modelReq, turn);

        // 回收工具调用相关上下文（发射 echo_recycle_map）
        new HitlHistoryCompactor(this).recycleToolMessage(session, modelReq);

        // 工具执行后安全边界：投递待处理消息（回收之后、system 合并/模型调用之前）
        drainPendingMessages(session, modelReq, turn);

        // system 消息合并置顶
        HitlHistoryCompactor.mergeTopSystemMessage(modelReq.getMessageList(), ctx);

        // 暴露给模型的工具快照（不含结构化临时工具）
        session.setToolList(new CopyOnWriteArrayList<>(modelReq.getToolList()));

        // 结构化输出时，额外注入结果工具
        ToolRawDefinition structureResultTool = session.getStructureResultTool();
        if (structureResultTool != null) {
            modelReq.getToolList().add(structureResultTool);
        }

        // 回显 LRU 工具名列表：最近调用的工具（调用前确定）与动态加载的工具（工具调用完成后确定）已提升到头部，
        // 语义推荐工具（LLM 推理前确定）已参与保留；三者变更都结束、最终名称列表不再变化的位置，
        // 只能是工具调用完成之后、开始 LLM API 调用之前，因此在此处（模型调用前一步）做回显
        if (ctx.isEnableTools() && ctx.isEnableLruTools()) {
            // payload 为 session.lruToolNames 的拷贝，不等同于本轮 definition_tool 暴露全集：
            // 框架固定工具仅当调用方预置在 lruToolNames 中时才包含；可能临时含源中不存在的名或超 maxLruToolsCount，下一轮 LruToolFilter 裁剪收敛
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_LRU_TOOLS, new ArrayList<>(session.getLruToolNames()));
        }

        // [enableDelegateCall] 封包 + tools 重写 + 动态尾消息（发送模型前唯一拦截点；invoke_tool 缺失时自动退化）
        if (ctx.isEnableDelegateCall()) {
            HitlDelegateCallSupport.rewriteToolsAndAppendTail(session, turn, modelReq);
        }

        // 模型推理（模型路由 / beforeModel / 回显请求载荷与进度 / around 链 / 流式分片观察 / afterModel）
        AssistantMessage resp = invokeModelWithPlugins(session, turn, modelReq);
        // [enableDelegateCall] 解包：invoke_tool → 真实工具（绝对透明；解析/校验失败原样保留）
        if (ctx.isEnableDelegateCall()) {
            resp = HitlDelegateCallSupport.unwrapAssistant(session, turn, resp);
        }
        if (resp == null) {
            throw new IllegalStateException("model generate result is null!");
        }

        // 转换结果并写入历史
        AiRequest usedReq = turn.getModelReq() == null ? modelReq : turn.getModelReq();
        usedReq.getMessageList().add(resp);
        HitlMessage hitlAssistant = fromAiMessage(session, resp);
        fireMessageStage(session, turn, HitlMessageStage.ASSISTANT_RECEIVED, hitlAssistant);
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

        // 单轮末尾阶段钩子
        fireMessageStage(session, turn, HitlMessageStage.TURN_FINISHED, null);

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
     * 判断历史是否处于插话安全边界：最后一条标准消息不能是带 tool_calls 的 assistant
     */
    protected boolean isInterjectSafeBoundary(List<HitlMessage> messageList) {
        return HitlSessionSupport.isInterjectSafeBoundary(messageList);
    }

    /**
     * 判断当前是否处于总结独占轮：总结轮期间不投递插话
     */
    protected boolean isSummaryExclusive(HitlAgentSession session) {
        return HitlSessionSupport.isSummaryExclusive(session);
    }

    /**
     * 在安全边界按 FIFO 一次性投递全部待处理消息（兼容入口）
     */
    protected void drainPendingMessages(HitlAgentSession session, AiRequest modelReq) {
        drainPendingMessages(session, modelReq, null);
    }

    /**
     * 在安全边界按 FIFO 一次性投递全部待处理消息
     */
    protected void drainPendingMessages(HitlAgentSession session, AiRequest modelReq, HitlTurnContext turn) {
        HitlSessionSupport.drainPendingMessages(this, session, modelReq, turn);
    }

    // ///////////////////////////////////////////////
    // 审批与结构化输出

    /**
     * 默认审批策略：带 auto tag 的工具自动放行，其余需要审批
     */
    public static final HitlToolCallApprovalStrategy DEFAULT_TOOL_CALL_APPROVAL_STRATEGY =
            new AnyTagAllowHitlToolCallApprovalStrategy(Collections.singletonList(AiTags.AUTO_VALUE));

    protected HitlToolCallApprovalStrategy getToolCallApprovalStrategy(HitlAgentContext ctx) {
        HitlToolCallApprovalStrategy approvalStrategy = ctx.getToolCallApprovalStrategy();
        if (approvalStrategy == null) {
            approvalStrategy = DEFAULT_TOOL_CALL_APPROVAL_STRATEGY;
        }
        return approvalStrategy;
    }

    /**
     * 工具调用审批判定（兼容入口）
     */
    protected boolean onToolCallsApproval(List<ToolCallRequest> toolCalls, HitlAgentSession session) {
        return onToolCallsApproval(toolCalls, session, createTurnContext(session));
    }

    /**
     * 工具调用审批判定：按插件管线中启用的 ApprovalPolicy 依次询问（任意 true 即需审批），
     * 预置全量审批表（需审批 reject=true，无需审批 reject=false），返回本轮是否暂停等待审批
     */
    protected boolean onToolCallsApproval(List<ToolCallRequest> toolCalls, HitlAgentSession session, HitlTurnContext turn) {
        return new HitlPluginInvoker(this).onToolCallsApproval(toolCalls, session, turn);
    }

    /**
     * 检查是否需要结构化输出：若已启用且尚未得到结果，注入结果存储指令与临时工具
     *
     * @return true 表示已注入指令，需要继续循环让模型调用结果工具
     */
    protected boolean handleStructureResult(HitlAgentSession session) {
        return HitlStructureResultSupport.handleStructureResult(this, session);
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
        return HitlStructureResultSupport.makeStructureResultTool(_name, _description, resultType, resultConsumer);
    }

    // ///////////////////////////////////////////////
    // 插件管线与协作方法

    /**
     * 构建会话生效的插件管线快照，合并优先级从低到高：
     * 内置默认插件 → 旧 API 适配器 → 容器插件 → Agent 级插件 → Session 级插件；同名后者覆盖前者
     */
    public HitlPipeline buildPipeline(HitlAgentSession session) {
        return new HitlPluginCoordinator(this).buildPipeline(session);
    }

    /**
     * 解析会话当前生效的插件管线（缓存失效或缺失时重建）
     */
    public HitlPipeline resolvePipeline(HitlAgentSession session) {
        ensureRuntime(session);
        return ensurePluginPipeline(session);
    }

    /**
     * 获取会话缓存的插件管线快照，脏标记为 true 或缺失时双检重建
     */
    protected HitlPipeline ensurePluginPipeline(HitlAgentSession session) {
        return new HitlPluginCoordinator(this).ensurePipeline(session);
    }

    /**
     * 创建本轮推理插件上下文（每轮创建一次，单轮内管线快照不变）
     */
    public HitlTurnContext createTurnContext(HitlAgentSession session) {
        ensureRuntime(session);
        return new HitlPluginCoordinator(this).createTurnContext(session);
    }

    /**
     * 上下文注入委托入口：按插件管线装配提示词前缀与工具列表（兼容旧 HitlContextInjector 调用）
     * <p>
     * 注意：仅装配并发射提示词槽位与 {@code definition_tool} 事件，不发射 {@code echo_lru_tools}；
     * {@code echo_lru_tools} 由推理轮在工具调用完成之后、模型调用之前统一发射
     */
    public void injectContext(HitlAgentSession session, AiRequest modelReq) {
        ensureRuntime(session);
        HitlPluginCoordinator coordinator = new HitlPluginCoordinator(this);
        HitlTurnContext turn = coordinator.createTurnContext(session);
        turn.setModelReq(modelReq);
        coordinator.applyPromptContributors(session, turn);
        coordinator.applyToolStage(session, turn);
    }

    /**
     * 提示词阶段：收集全部启用的 PromptContributor 片段，按 (slot.ordinal(), order) 稳定排序后
     * 统一重建系统消息前缀，并按片段声明的回显事件类型逐个发射
     */
    protected void applyPromptContributors(HitlAgentSession session, HitlTurnContext turn) {
        new HitlPluginCoordinator(this).applyPromptContributors(session, turn);
    }

    /**
     * 工具阶段：ToolManager.listTools + ToolContributor → ToolFilter 链 → 引擎保护名单保底 →
     * 发射 DEFINITION_TOOL 并填充本轮模型请求工具列表
     */
    protected void applyToolStage(HitlAgentSession session, HitlTurnContext turn) {
        new HitlPluginCoordinator(this).applyToolStage(session, turn);
    }

    /**
     * 模型调用阶段：resolveModel 路由 → beforeModel 改写 → 回显请求载荷与进度 →
     * ModelCallAround 链（终点为内置调用，流式分片回调 onChunk）→ afterModel 归约
     */
    protected AssistantMessage invokeModelWithPlugins(HitlAgentSession session, HitlTurnContext turn, AiRequest modelReq) {
        return new HitlPluginInvoker(this).invokeModelWithPlugins(session, turn, modelReq);
    }

    /**
     * 工具调用环绕入口：按管线中的 ToolCallAround 链包裹 ToolManager.callTool
     */
    public Object invokeToolCallAround(HitlAgentSession session, HitlTurnContext turn,
                                       ToolBaseCallRequest request, ToolManagerContract manager) throws Throwable {
        return new HitlPluginInvoker(this).invokeToolCallAround(session, turn, request, manager);
    }

    /**
     * 将 HitlMessage 转换为 AiMessage：优先使用管线中该消息类型注册的 MessageCodec，未命中走内置转换
     */
    public AiMessage toAiMessage(HitlAgentSession session, HitlMessage msg) {
        return new HitlPluginCoordinator(this).toAiMessage(session, msg);
    }

    /**
     * 将 AiMessage 转换为 HitlMessage：优先询问管线中的 MessageCodec（返回非 null 即采用），未命中走内置转换
     */
    public HitlMessage fromAiMessage(HitlAgentSession session, AiMessage aiMsg) {
        return new HitlPluginCoordinator(this).fromAiMessage(session, aiMsg);
    }

    /**
     * 深拷贝消息（用于历史归档）：优先使用该消息类型注册的 MessageCodec，未命中走内置拷贝
     */
    public HitlMessage copyMessage(HitlAgentSession session, HitlMessage msg) {
        return new HitlPluginCoordinator(this).copyMessage(session, msg);
    }

    /**
     * 触发消息生命周期阶段钩子（观察类：异常隔离并通过 echo_error 上报）
     */
    public void fireMessageStage(HitlAgentSession session, HitlTurnContext turn, HitlMessageStage stage, HitlMessage msg) {
        new HitlPluginCoordinator(this).fireMessageStage(session, turn, stage, msg);
    }

    /**
     * 历史压缩与截断（兼容入口）
     */
    public boolean applyHistoryCompress(HitlAgentSession session) {
        return applyHistoryCompress(session, createTurnContext(session));
    }

    /**
     * 历史压缩与截断：按管线中的 HistoryCompressPolicy 依次询问，采用第一个 triggered 的决策，
     * 由引擎统一执行配对修复、归档、替换与阶段钩子
     */
    protected boolean applyHistoryCompress(HitlAgentSession session, HitlTurnContext turn) {
        ensureRuntime(session);
        return new HitlPluginCoordinator(this).applyHistoryCompress(session, turn);
    }

    /**
     * 归档被丢弃的历史消息：将原列表中未保留在新列表中的消息（按对象身份判定）深拷贝追加到 session.historyList，
     * 保证 historyList + messageList 组成完整会话历史，且后续仍保留在 messageList 中的消息不会重复归档；
     * 控制面 enableKeepHistoryList=false 时不归档
     *
     * @param session    会话
     * @param beforeList 归档前的消息列表
     * @param afterList  归档后的消息列表（其中的消息不归档）
     * @param turn       本轮推理上下文，可为 null
     * @return 本次归档的消息副本列表
     */
    public List<HitlMessage> archiveDiscardedHistory(HitlAgentSession session,
                                                     List<HitlMessage> beforeList,
                                                     List<HitlMessage> afterList,
                                                     HitlTurnContext turn) {
        return new HitlPluginCoordinator(this).archiveDiscardedHistory(session, beforeList, afterList, turn);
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
        HitlSessionSupport.ensureRuntime(this, session);
    }

    /**
     * 归一化回收映射：保证为 ConcurrentHashMap 且不含 null key/value
     */
    protected void normalizeRecycleMap(HitlAgentSession session) {
        HitlSessionSupport.normalizeRecycleMap(session);
    }

}
