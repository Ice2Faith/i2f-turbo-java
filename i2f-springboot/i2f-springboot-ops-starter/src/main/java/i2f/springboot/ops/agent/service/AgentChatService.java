package i2f.springboot.ops.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import i2f.ai.rest.openai.model.data.OpenAiAssistantMessage;
import i2f.ai.rest.openai.model.data.OpenAiSystemMessage;
import i2f.ai.rest.openai.model.data.OpenAiToolMessage;
import i2f.ai.rest.openai.model.data.OpenAiUserMessage;
import i2f.ai.std.agent.hitl.*;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.hitl.runtime.impl.DelegatingHitlRuntimeContext;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.agent.hitl.tool.HitlToolPreCalledResult;
import i2f.ai.std.agent.hitl.tools.DynamicToolLoaderTools;
import i2f.ai.std.agent.hitl.tools.RecycleTools;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.ToolCallContextHolder;
import i2f.ai.std.tool.ToolManager;
import i2f.springboot.ai.rags.MemoryTools;
import i2f.springboot.ops.agent.data.AgentEventTypes;
import i2f.springboot.ops.agent.data.AgentOperateDto;
import i2f.springboot.ops.agent.support.*;
import i2f.springboot.ops.common.OpsSecureDto;
import i2f.springboot.ops.common.OpsSecureReturn;
import i2f.springboot.ops.common.OpsSecureTransfer;
import i2f.springboot.ops.common.OpsTimeCounter;
import i2f.springboot.ops.openai.data.OpenAiMessageVo;
import i2f.springboot.ops.openai.data.OpenAiToolApprovalDto;
import i2f.springboot.ops.openai.data.OpenAiWebjsToolResult;
import i2f.springboot.ops.openai.properties.OpenAiOpsProperties;
import i2f.springboot.ops.openai.tool.impl.SessionRecordTools;
import i2f.springboot.ops.openai.tool.impl.TmpFileTools;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import javax.servlet.http.HttpServletRequest;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Agent 对话编排服务
 * <p>
 * 每 /stream 请求临时构建一个独立的 HitlAgent + Session，模型通过会话级运行期上下文
 * {@code HitlRuntimeContext}（委托包装 Agent 自身上下文的 {@link DelegatingHitlRuntimeContext}
 * 仅覆盖请求级模型与工具管理器）解析，工具线程池复用基座 {@code HitlAgent.SHARED_TOOL_POOL}；
 * 请求结束即丢弃，服务端不跨请求保存会话状态；仅在驱动期间保留临时 {@link AgentActiveRun}，
 * 用于支持运行中的 /interject 与 /cancel。
 * <p>
 * 职责：
 * <ul>
 *     <li>入参解密与校验（必填字段、sessionId 格式、消息上限、单条文本长度上限）</li>
 *     <li>请求级上下文准备（recycleMap/sessionRecordsMap/memoryBucket）与种子消息转换</li>
 *     <li>构建控制面、工具包装器、提示注入、临时 session（含 extensions）与事件桥接</li>
 *     <li>在共享驱动线程池执行驱动（审批回填 / 预置插话 / 普通恢复），收尾回显与 [DONE]</li>
 *     <li>/interject 运行中入队、/cancel 中断驱动线程</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc Agent 对话编排服务
 */
@Slf4j
@Component
public class AgentChatService implements DisposableBean {

    /**
     * 单次请求允许携带的最大消息条数
     */
    public static final int MAX_MESSAGE_COUNT = 2000;

    /**
     * 单条消息文本最大长度（字符）
     */
    public static final int MAX_MESSAGE_TEXT_LENGTH = 2 * 1024 * 1024;

    /**
     * 驱动开始阶段进度文案
     */
    public static final String PROGRESS_REQUEST_HANDLING = "请求处理中...";

    /**
     * 驱动线程池队列长度（与旧控制器 pool 队列保持一致）
     */
    protected static final int DRIVER_POOL_QUEUE_SIZE = 16;

    /**
     * session.extensions 扩展键：前端会话标识
     */
    public static final String SESSION_EXT_SESSION_ID = "agent.sessionId";

    /**
     * session.extensions 扩展键：前端请求动作（如总结历史）
     */
    public static final String SESSION_EXT_ACTION = "agent.action";

    /**
     * session.extensions 扩展键：本次请求模型名称
     */
    public static final String SESSION_EXT_MODEL = "agent.model";

    /**
     * session.extensions 扩展键：会话记录映射（与工具上下文中 sessionRecordsMap 共享同一实例）
     */
    public static final String SESSION_EXT_SESSION_RECORDS_MAP = "agent.sessionRecordsMap";

    @Autowired
    protected OpsSecureTransfer transfer;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired(required = false)
    protected ToolManager toolManager;

    @Autowired(required = false)
    protected RagWorker ragWorker;

    @Autowired(required = false)
    protected SkillsTools skillsTools;

    @Autowired(required = false)
    protected TmpFileTools tmpFileTools;

    @Autowired(required = false)
    protected HitlAgent hitlAgent;

    /**
     * 基座自动配置的本地工具 Bean（i2f.springboot.ai.tools.dynamic-tool-loader.enable 默认 true）
     */
    @Autowired(required = false)
    protected DynamicToolLoaderTools dynamicToolLoaderTools;

    /**
     * 基座自动配置的回收工具 Bean（i2f.springboot.ai.tools.recycle.enable 默认 true）
     */
    @Autowired(required = false)
    protected RecycleTools recycleTools;

    /**
     * 基座自动配置的运行期上下文默认实现 Bean（作为会话级委托上下文的父上下文）
     */
    @Autowired(required = false)
    protected HitlRuntimeContext hitlRuntimeContext;

    @Autowired
    protected OpenAiOpsProperties properties;

    /**
     * 共享驱动线程池：每个 /stream 请求任务在其中同步驱动临时 HitlAgent
     */
    protected final ExecutorService driverPool = createDriverPool();

    protected final AgentPromptInjector promptInjector = new AgentPromptInjector();

    protected static ExecutorService createDriverPool() {
        int cpus = Runtime.getRuntime().availableProcessors();
        return HitlAgent.createPool(cpus * 2 + 2, cpus * 4 + 2, DRIVER_POOL_QUEUE_SIZE);
    }

    @Override
    public void destroy() {
        shutdownQuietly(driverPool);
        // 工具线程池由基座 HitlAgent.SHARED_TOOL_POOL 统一提供，此处不负责关闭
    }

    protected static void shutdownQuietly(ExecutorService pool) {
        if (pool == null) {
            return;
        }
        try {
            pool.shutdown();
        } catch (Throwable e) {
            log.debug("shutdown pool error: " + e.getMessage(), e);
        }
    }

    // ///////////////////////////////////////////////
    // /stream

    /**
     * 处理 /stream 请求：解密校验后在共享线程池异步驱动并写出 SSE
     * <p>
     * 为保留原始 JSON（前端 assistant.reasoning_content 字段不在 DTO 中），
     * 先取明文 JSON 再反序列化为 {@link AgentOperateDto}。
     */
    public void stream(OpsSecureDto reqDto, HttpServletRequest httpRequest, SseEmitter emitter) {
        String rawJson;
        AgentOperateDto req;
        try {
            rawJson = transfer.recvJson(reqDto);
            OpsTimeCounter.begin();
            req = objectMapper.readValue(rawJson, AgentOperateDto.class);
        } catch (Throwable e) {
            log.warn("agent stream decode request error: " + e.getMessage(), e);
            sendDecodeError(emitter, e);
            return;
        }
        if (req == null) {
            sendDecodeError(emitter, new IllegalArgumentException("request must not be null!"));
            return;
        }

        SseSecureWriter writer = new SseSecureWriter(emitter, transfer, objectMapper, req.isEncryptOutput());
        try {
            validateRequest(req);
        } catch (Throwable e) {
            log.warn("agent stream validate request error: " + e.getMessage(), e);
            writer.sendError(e);
            writer.sendDone();
            writer.complete();
            return;
        }

        final String finalRawJson = rawJson;
        try {
            CompletableFuture.runAsync(() -> executeStream(finalRawJson, req, httpRequest, writer), driverPool);
        } catch (Throwable e) {
            log.warn("submit agent stream task error: " + e.getMessage(), e);
            writer.sendError(e);
            writer.sendDone();
            writer.complete();
        }
    }

    /**
     * 解密失败时发送加密错误信封并结束输出（此时无法确定加密开关）
     */
    protected void sendDecodeError(SseEmitter emitter, Throwable e) {
        try {
            OpsTimeCounter.begin();
            OpsSecureReturn<?> resp = transfer.error(e);
            emitter.send(objectMapper.writeValueAsString(resp));
            emitter.complete();
        } catch (Throwable ex) {
            log.warn("send agent stream decode error failed: " + ex.getMessage(), ex);
            try {
                emitter.completeWithError(ex);
            } catch (Throwable ignored) {
                // ignore
            }
        }
    }

    /**
     * 驱动线程主流程：构建临时运行上下文、注册 ActiveRun、驱动并收尾
     */
    protected void executeStream(String rawJson,
                                 AgentOperateDto req,
                                 HttpServletRequest httpRequest,
                                 SseSecureWriter writer) {
        String sessionId = resolveSessionId(req);
        AgentActiveRun run = null;
        try {
            // 清理线程复用可能残留的上下文与中断标记
            AgentToolContextAdapter.clear();
            OpsTimeCounter.begin();
            run = buildRun(rawJson, req, httpRequest, writer, sessionId);
            AgentActiveRunRegistry.register(run);
            run.setDriverThread(Thread.currentThread());
            AgentToolContextAdapter.begin(run);

            writer.sendObject(PROGRESS_REQUEST_HANDLING, AgentEventTypes.ECHO_PROGRESS);
            drive(run);
            AgentToolContextAdapter.finishEcho(run);
            writer.sendDone();
            writer.complete();
        } catch (Throwable e) {
            log.warn("agent stream execute error, sessionId=" + sessionId + ", " + e.getMessage(), e);
            writer.sendError(e);
            writer.sendDone();
            writer.complete();
        } finally {
            if (run != null) {
                AgentActiveRunRegistry.unregister(sessionId, run);
                run.markFinished();
            }
            AgentToolContextAdapter.clear();
            ToolCallContextHolder.clear();
        }
    }

    /**
     * 构建本次请求的临时运行上下文（模型工厂/Agent/Session/事件桥接均按请求新建）
     */
    protected AgentActiveRun buildRun(String rawJson,
                                      AgentOperateDto req,
                                      HttpServletRequest httpRequest,
                                      SseSecureWriter writer,
                                      String sessionId) throws Exception {
        // 1. 请求级上下文：回收映射、会话记录映射（与工具共享同一实例）、记忆桶
        // 注：RecycleTools 上下文键由 AgentToolContextAdapter.begin 在驱动线程注入
        Map<String, String> recycleMap = normalizeRecycleMap(req.getRecycleMap());
        req.setRecycleMap(recycleMap);
        Map<String, String> sessionRecordsMap = SessionRecordTools.replaceAllInContextHolder(req.getSessionRecordsMap());
        req.setSessionRecordsMap(sessionRecordsMap);
        MemoryTools.setMemoryBucket(req.getMemoryBucket());

        // 2. 前端全量消息 -> 基座种子消息
        AgentMessageConverter converter = createConverter();
        AtomicBoolean hasAttachFiles = new AtomicBoolean(false);
        List<HitlMessage> seedMessages = convertSeedMessages(rawJson, req, converter, hasAttachFiles);

        // 3. 请求级工具包装器与固定工具集合（用于 LRU 前置保护；优先复用基座自动配置的本地工具 Bean）
        AgentToolManagerWrapper toolWrapper = new AgentToolManagerWrapper(
                toolManager, req, collectLocalToolBeans());
        LinkedHashSet<String> fixedToolNames = AgentToolManagerWrapper.collectFixedToolNames(
                req, hasAttachFiles.get(), toolWrapper.listTools());

        // 4. 控制面配置 + 每请求临时 HitlAgent（Agent 自身上下文优先使用基座默认实现 Bean）
        HitlAgentContext ctx = AgentContextMapper.map(req, fixedToolNames.size());
        HitlAgent agent = createAgent();

        // 5. 创建临时 session，通过 session.extensions 暴露请求级扩展信息，并挂接会话级运行期上下文
        HitlRequest seedReq = new HitlRequest();
        seedReq.setMessageList(seedMessages);
        HitlAgentSession session = agent.createSession(seedReq, ctx);
        session.setSessionId(sessionId);
        session.extension(SESSION_EXT_SESSION_ID, sessionId)
                .extension(SESSION_EXT_ACTION, req.getAction())
                .extension(SESSION_EXT_MODEL, req.getCompletion().getModel())
                .extension(SESSION_EXT_SESSION_RECORDS_MAP, sessionRecordsMap);
        // 会话优先：委托包装 Agent 自身上下文，仅覆盖请求级模型与请求级工具包装器
        session.setRuntimeContext(buildSessionRuntime(agent, toolWrapper, req));

        // 6. 创建运行态并绑定工具包装器
        AgentActiveRun run = new AgentActiveRun(
                sessionId, req, agent, session, writer, httpRequest, sessionRecordsMap, recycleMap);
        run.getHasAttachFiles().set(hasAttachFiles.get());
        toolWrapper.bindRun(run);

        // 7. 系统提示词注入（插入种子头部）并同步回 session
        promptInjector.inject(run, seedMessages);
        session.setMessageList(new CopyOnWriteArrayList<>(seedMessages));

        // 8. 预置会话运行态：回收映射/固定LRU工具/预执行工具结果
        session.setRecycleMap(recycleMap);
        session.setLruToolNames(buildLruToolNames(req.getLruToolNames(), fixedToolNames));
        session.setToolPreCalledResultList(buildPreCalledResults(req.getWebjsToolResults()));

        // 9. 订阅基座事件 -> 前端 SSE 协议
        String modelName = req.getCompletion().getModel();
        AgentEventBridge bridge = new AgentEventBridge(run, converter, modelName);
        session.onEvent(bridge::handle);
        return run;
    }

    /**
     * 收集基座自动配置的本地工具 Bean，供工具包装器优先复用
     * <p>
     * 未注入时由 {@link AgentToolManagerWrapper} 在本地补齐同名工具实例。
     */
    protected List<Object> collectLocalToolBeans() {
        List<Object> ret = new ArrayList<>();
        if (dynamicToolLoaderTools != null) {
            ret.add(dynamicToolLoaderTools);
        }
        if (recycleTools != null) {
            ret.add(recycleTools);
        }
        return ret;
    }

    /**
     * 构建每请求临时 HitlAgent：优先使用基座自动配置的运行期上下文默认实现 Bean 作为 Agent 自身上下文；
     * 请求级模型与工具管理器由会话级委托上下文覆盖（见 {@link #buildSessionRuntime}）
     */
    protected HitlAgent createAgent() {
        if (hitlAgent != null) {
            return hitlAgent;
        }
        HitlAgent agent = new HitlAgent();
        if (hitlRuntimeContext != null) {
            agent.setRuntimeContext(hitlRuntimeContext);
        }
        return agent;
    }

    /**
     * 构建会话级运行期上下文：以 Agent 自身上下文为父，仅覆盖请求级模型、工具包装器与共享依赖
     * <p>
     * 通过委托包装器部分覆盖而非直接修改共享的基座默认实现 Bean，保证请求级隔离；
     * 基座解析规则为 Session 优先，Session 未指定时回退 Agent 自身上下文。
     */
    protected HitlRuntimeContext buildSessionRuntime(HitlAgent agent,
                                                     AgentToolManagerWrapper toolWrapper,
                                                     AgentOperateDto req) {
        DelegatingHitlRuntimeContext runtime = new DelegatingHitlRuntimeContext(agent.getRuntimeContext());
        runtime.withToolManager(toolWrapper);
        runtime.withModel(AgentModelFactory.create(req));
        if (ragWorker != null) {
            runtime.withRagWorker(ragWorker);
        }
        if (skillsTools != null) {
            runtime.withSkillsTools(skillsTools);
        }
        return runtime;
    }

    /**
     * 按请求类型选择驱动入口：审批回填 / 预置插话 / 普通恢复
     */
    protected void drive(AgentActiveRun run) {
        HitlAgent agent = run.getAgent();
        HitlAgentSession session = run.getSession();
        AgentOperateDto req = run.getReq();

        // 审批回填：写入审批表后恢复驱动（基座执行工具并继续推理）
        List<OpenAiToolApprovalDto> approvalList = req.getToolApprovalList();
        if (approvalList != null && !approvalList.isEmpty()) {
            agent.resolveApproval(session, toHitlApprovals(approvalList));
            return;
        }

        // 兼容旧协议的请求携带 interject：入待投递队列并驱动（总结轮忽略插话）
        OpenAiMessageVo interject = req.getInterject();
        if (interject != null && !run.isSummaryHistoryAction()) {
            HitlMessage msg = toInterjectMessage(run, interject);
            if (msg != null) {
                run.registerInterjectMessage(msg, interject);
                HitlRequest append = new HitlRequest();
                append.add(msg);
                agent.append(session, append);
                return;
            }
            log.warn("skip unsupported interject message type: " + interject.getType());
        }

        agent.resume(session);
    }

    // ///////////////////////////////////////////////
    // /interject 与 /cancel

    /**
     * 运行中插话：定位活跃 ActiveRun，转换消息并在运行态下只入待投递队列
     *
     * @return 处理结果（accepted + message）
     */
    public Map<String, Object> interject(AgentOperateDto req) throws Exception {
        if (req == null || !AgentActiveRunRegistry.isValidSessionId(req.getSessionId())) {
            throw new IllegalArgumentException("invalid sessionId!");
        }
        OpenAiMessageVo interject = req.getInterject();
        if (interject == null) {
            throw new IllegalArgumentException("interject message must not be null!");
        }
        AgentActiveRun run = AgentActiveRunRegistry.get(req.getSessionId());
        if (run == null || !run.isRunning()) {
            return buildResult(false, "session is not running!");
        }
        if (run.isSummaryHistoryAction()) {
            return buildResult(false, "summary history round does not accept interject!");
        }

        HitlMessage msg = toInterjectMessage(run, interject);
        if (msg == null) {
            throw new IllegalArgumentException("unsupported interject message type: " + interject.getType());
        }
        // 仅在会话处于运行态时入队，避免与驱动线程竞争导致重复驱动
        if (!enqueueInterject(run, msg)) {
            return buildResult(false, "session is not running!");
        }
        run.registerInterjectMessage(msg, interject);
        return buildResult(true, "interject accepted!");
    }

    /**
     * 取消运行中的请求：中断驱动线程（基座在每轮推理前检查中断状态）
     */
    public boolean cancel(String sessionId) {
        if (!AgentActiveRunRegistry.isValidSessionId(sessionId)) {
            throw new IllegalArgumentException("invalid sessionId!");
        }
        return AgentActiveRunRegistry.cancel(sessionId);
    }

    /**
     * 运行中入队插话消息：在会话锁内确认 running 后只写入待投递队列
     */
    protected boolean enqueueInterject(AgentActiveRun run, HitlMessage msg) {
        HitlAgentSession session = run.getSession();
        synchronized (session.mutex()) {
            if (!session.isRunning()) {
                return false;
            }
            if (session.getPendingMessageList() == null) {
                session.setPendingMessageList(new CopyOnWriteArrayList<>());
            }
            session.getPendingMessageList().add(msg);
            return true;
        }
    }

    protected Map<String, Object> buildResult(boolean accepted, String message) {
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("accepted", accepted);
        ret.put("message", message);
        return ret;
    }

    // ///////////////////////////////////////////////
    // 请求校验

    protected void validateRequest(AgentOperateDto req) {
        if (req == null) {
            throw new IllegalArgumentException("request must not be null!");
        }
        if (req.getMeta() == null) {
            throw new IllegalArgumentException("meta must not be null!");
        }
        String baseUrl = req.getMeta().getBaseUrl();
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("meta.baseUrl must not be blank!");
        }
        String trimmedUrl = baseUrl.trim().toLowerCase();
        if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
            throw new IllegalArgumentException("meta.baseUrl must start with http:// or https://!");
        }
        if (req.getCompletion() == null) {
            throw new IllegalArgumentException("completion must not be null!");
        }
        String model = req.getCompletion().getModel();
        if (model == null || model.trim().isEmpty()) {
            throw new IllegalArgumentException("completion.model must not be blank!");
        }
        List<OpenAiMessageVo> messages = req.getCompletion().getMessages();
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("completion.messages must not be empty!");
        }
        if (messages.size() > MAX_MESSAGE_COUNT) {
            throw new IllegalArgumentException("completion.messages size exceeds limit: " + MAX_MESSAGE_COUNT);
        }
        for (OpenAiMessageVo item : messages) {
            validateMessageTextLength(item);
        }
    }

    protected void validateMessageTextLength(OpenAiMessageVo item) {
        if (item == null) {
            return;
        }
        String text = null;
        if (item.getUser() instanceof OpenAiUserMessage) {
            text = ((OpenAiUserMessage) item.getUser()).getContent();
        } else if (item.getSystem() instanceof OpenAiSystemMessage) {
            text = ((OpenAiSystemMessage) item.getSystem()).getContent();
        } else if (item.getTool() instanceof OpenAiToolMessage) {
            text = ((OpenAiToolMessage) item.getTool()).getContent();
        } else if (item.getAssistant() instanceof OpenAiAssistantMessage) {
            text = ((OpenAiAssistantMessage) item.getAssistant()).getContent();
        }
        if (text != null && text.length() > MAX_MESSAGE_TEXT_LENGTH) {
            throw new IllegalArgumentException("message text length exceeds limit: " + MAX_MESSAGE_TEXT_LENGTH);
        }
    }

    // ///////////////////////////////////////////////
    // 消息与数据准备

    protected AgentMessageConverter createConverter() {
        return new AgentMessageConverter(objectMapper, tmpFileTools, properties);
    }

    /**
     * 全量前端消息转换为种子消息，并从原始 JSON 补充 assistant.reasoning_content
     */
    protected List<HitlMessage> convertSeedMessages(String rawJson,
                                                    AgentOperateDto req,
                                                    AgentMessageConverter converter,
                                                    AtomicBoolean hasAttachFiles) throws Exception {
        List<HitlMessage> ret = new ArrayList<>();
        List<OpenAiMessageVo> voList = req.getCompletion() == null ? null : req.getCompletion().getMessages();
        if (voList == null || voList.isEmpty()) {
            return ret;
        }
        List<String> reasoningList = extractReasoningContents(rawJson);
        for (int i = 0; i < voList.size(); i++) {
            OpenAiMessageVo item = voList.get(i);
            if (item == null) {
                continue;
            }
            String reasoning = i < reasoningList.size() ? reasoningList.get(i) : null;
            HitlMessage msg = converter.toHitlMessage(item, req, hasAttachFiles, reasoning);
            if (msg != null) {
                ret.add(msg);
            }
        }
        return ret;
    }

    /**
     * 从原始请求 JSON 提取每条消息的 completion.messages[i].assistant.reasoning_content
     */
    protected List<String> extractReasoningContents(String rawJson) {
        List<String> ret = new ArrayList<>();
        if (rawJson == null || rawJson.isEmpty()) {
            return ret;
        }
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            JsonNode messages = root.path("completion").path("messages");
            if (!messages.isArray()) {
                return ret;
            }
            for (JsonNode node : messages) {
                JsonNode reasoning = node.path("assistant").path("reasoning_content");
                ret.add(reasoning.isTextual() ? reasoning.asText() : null);
            }
        } catch (Throwable e) {
            log.warn("extract reasoning_content error: " + e.getMessage(), e);
        }
        return ret;
    }

    protected HitlMessage toInterjectMessage(AgentActiveRun run, OpenAiMessageVo interject) {
        try {
            return createConverter().toHitlMessage(interject, run.getReq(), run.getHasAttachFiles());
        } catch (Throwable e) {
            throw new IllegalArgumentException("convert interject message error: " + e.getMessage(), e);
        }
    }

    protected List<HitlToolCallApproval> toHitlApprovals(List<OpenAiToolApprovalDto> list) {
        List<HitlToolCallApproval> ret = new ArrayList<>();
        for (OpenAiToolApprovalDto item : list) {
            if (item == null) {
                continue;
            }
            HitlToolCallApproval approval = new HitlToolCallApproval();
            approval.setId(item.getTool_call_id());
            approval.setReject(item.isReject());
            approval.setRejectReason(item.getRejectReason());
            ret.add(approval);
        }
        return ret;
    }

    protected List<HitlToolPreCalledResult> buildPreCalledResults(List<OpenAiWebjsToolResult> list) {
        List<HitlToolPreCalledResult> ret = new ArrayList<>();
        if (list == null || list.isEmpty()) {
            return ret;
        }
        for (OpenAiWebjsToolResult item : list) {
            if (item == null) {
                continue;
            }
            HitlToolPreCalledResult pre = new HitlToolPreCalledResult();
            pre.setId(item.getTool_call_id());
            pre.setContent(item.getContent());
            ret.add(pre);
        }
        return ret;
    }

    /**
     * 构建 LRU 工具名列表：固定工具前置（避免被裁剪），再接请求 lruToolNames 去重
     */
    protected List<String> buildLruToolNames(List<String> reqLruToolNames, LinkedHashSet<String> fixedToolNames) {
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        if (fixedToolNames != null) {
            merged.addAll(fixedToolNames);
        }
        if (reqLruToolNames != null) {
            for (String name : reqLruToolNames) {
                if (name != null && !name.isEmpty()) {
                    merged.add(name);
                }
            }
        }
        return new ArrayList<>(merged);
    }

    /**
     * 归一化回收映射：并发 Map 且过滤 null key/value（与 session/工具共享同一实例）
     */
    protected Map<String, String> normalizeRecycleMap(Map<String, String> source) {
        Map<String, String> ret = new ConcurrentHashMap<>();
        if (source == null || source.isEmpty()) {
            return ret;
        }
        for (Map.Entry<String, String> entry : source.entrySet()) {
            if (entry == null || entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            ret.put(entry.getKey(), entry.getValue());
        }
        return ret;
    }

    protected String resolveSessionId(AgentOperateDto req) {
        String sessionId = req == null ? null : req.getSessionId();
        if (AgentActiveRunRegistry.isValidSessionId(sessionId)) {
            return sessionId;
        }
        return HitlAgentSession.newSessionId();
    }
}
