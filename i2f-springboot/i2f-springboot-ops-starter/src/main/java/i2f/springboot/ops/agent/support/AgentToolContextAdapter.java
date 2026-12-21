package i2f.springboot.ops.agent.support;

import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.tool.ToolCallContextHolder;
import i2f.ai.std.tools.LocalFileTools;
import i2f.ai.std.tools.SessionRecordTools;
import i2f.ai.std.tools.core.RecycleTools;
import i2f.springboot.ai.rags.MemoryTools;
import i2f.springboot.ops.agent.data.AgentEventTypes;
import i2f.springboot.ops.agent.data.AgentOperateDto;
import i2f.springboot.ops.agent.data.AiMessageVo;
import i2f.springboot.ops.agent.service.AgentActiveRun;
import i2f.springboot.ops.ai.async.AsyncTaskItem;
import i2f.springboot.ops.ai.tools.TmpFileTools;
import i2f.springboot.ops.ai.util.HttpServletToolContextUtil;

import java.util.List;
import java.util.Map;

/**
 * 工具运行上下文适配器
 * <p>
 * 负责在驱动线程内为工具补齐请求级上下文（{@code req}、{@code sessionRecordsMap}、
 * {@code recycleMap}（基座 {@link RecycleTools#CONTEXT_KEY_RECYCLE_MAP}）、{@code memoryBucket}、
 * HTTP 头/参数等），并在驱动收尾阶段补发收尾事件
 * （{@code echo_truth_sync}、{@code echo_session_records_map}、
 * {@code echo_attach_files}、{@code echo_async_tasks}）。
 * <p>
 * 说明：{@code echo_recycle_map} 由基座历史回收阶段发射并经事件桥接转发，此处不重复补发。
 * <p>
 * 上下文在驱动线程调用 {@link #begin(AgentActiveRun)} 注入，基座在工具执行前通过
 * {@code ToolCallContextHolder.copyOf()} 采集全部键并传播到工具线程，因此工具键可在
 * 工具线程内生效；驱动结束后统一 {@link #clear()} 清理，防止线程复用串扰。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc 工具运行上下文适配器
 */
public class AgentToolContextAdapter {

    /**
     * 工具上下文键：从 ToolCallContextHolder 获取当前请求参数（TruthStoreTools 等依赖）
     */
    public static final String TOOL_CONTEXT_KEY_REQ = "req";

    /**
     * 工具消息回传文件后注入给模型的固定用户提示文案
     */
    public static final String TOOL_RETURNS_FILE_CONTENT = "here is tool returns files";

    /**
     * 回显给前端的工具附件系统提示文案
     */
    public static final String TOOL_RESPONSE_FILES_PROMPT = "tool response files";

    /**
     * 回显给前端的异步任务系统提示文案
     */
    public static final String TOOL_RESPONSE_ASYNC_TASKS_PROMPT = "tool response async tasks";

    private AgentToolContextAdapter() {
    }

    /**
     * 在驱动线程内注入工具所需的请求级上下文
     * <p>
     * 必须在调用基座驱动的线程上执行（与基座 prefill 相同线程），基座采集上下文快照时会包含这些键。
     * 注意：ToolCallContextHolder 不共享实例引用，因此 sessionRecordsMap 与 recycleMap 必须传入
     * 与 req / Session 相同的 Map 实例。
     * <p>
     * {@link RecycleTools} 的 ref_content 从 {@code ToolCallContextHolder} 读取回收映射
     * （{@link RecycleTools#CONTEXT_KEY_RECYCLE_MAP}），基座历史回收时会写入同一上下文键，
     * 此处注入与 session.recycleMap 相同的实例以保持双向同步。
     */
    public static void begin(AgentActiveRun run) {
        if (run == null) {
            return;
        }
        AgentOperateDto req = run.getReq();
        HttpServletToolContextUtil.fillToolContext(run.getHttpRequest());
        ToolCallContextHolder.put(TOOL_CONTEXT_KEY_REQ, req);
        ToolCallContextHolder.put(SessionRecordTools.TOOL_CONTEXT_KEY, run.getSessionRecordsMap());

        LocalFileTools.ContextDto localFileContext = new LocalFileTools.ContextDto();
        localFileContext.setFullAccess(req.isEnableFullAccess());
        LocalFileTools.contextFullAccess(localFileContext);

        Map<String, String> recycleMap = run.getSession() == null ? null : run.getSession().getRecycleMap();
        if (recycleMap != null) {
            RecycleTools.setRecycleMap(recycleMap);
        }
        if (req != null) {
            MemoryTools.setMemoryBucket(req.getMemoryBucket());
        }
    }

    /**
     * 清理当前线程工具上下文与中断标记（线程池复用前必须清理，避免残留中断状态串扰后续任务）
     */
    public static void clear() {
        ToolCallContextHolder.clear();
        Thread.interrupted();
    }

    /**
     * 驱动收尾阶段补发收尾事件（由适配层补发，基座不产生）
     * <p>
     * 顺序：truth_sync -> attach_files -> async_tasks -> session_records_map。
     */
    public static void finishEcho(AgentActiveRun run) {
        if (run == null || run.getWriter() == null || run.getWriter().isClosed()) {
            return;
        }
        AgentOperateDto req = run.getReq();
        req.setTruthContent(run.getTruthStoreContext().getTruthContent());
        req.setEnableFullAccess(run.getLocalFileContext().isFullAccess());

        SseSecureWriter writer = run.getWriter();
        echoTruthSync(req, writer);
        echoToolAttachFiles(run, writer);
        echoAsyncTasks(run, writer);
        echoSessionRecordsMap(run, writer);
    }

    protected static void echoTruthSync(AgentOperateDto req, SseSecureWriter writer) {
        if (req == null || !req.isEnableTruth()) {
            return;
        }
        AiMessageVo vo = new AiMessageVo();
        vo.setType(AgentEventTypes.ECHO_TRUTH_SYNC);
        vo.setEcho_truth_sync(new SystemMessage(req.getTruthContent()));
        writer.sendObject(vo, AgentEventTypes.ECHO_TRUTH_SYNC);
    }

    protected static void echoToolAttachFiles(AgentActiveRun run, SseSecureWriter writer) {
        List<TmpFileTools.UploadTmpFileMetadata> sendToUser = run.collectSendToUserAttachFiles();
        if (!sendToUser.isEmpty()) {
            AiMessageVo vo = new AiMessageVo();
            vo.setType(AgentEventTypes.ECHO_ATTACH_FILES);
            vo.setEcho_attach_files(new SystemMessage(TOOL_RESPONSE_FILES_PROMPT));
            vo.setAttachFiles(sendToUser);
            writer.sendObject(vo, AgentEventTypes.ECHO_ATTACH_FILES);
        }

        List<TmpFileTools.UploadTmpFileMetadata> sendToLlm = run.collectSendToLlmAttachFiles();
        if (!sendToLlm.isEmpty()) {
            AiMessageVo vo = new AiMessageVo();
            vo.setType(AgentEventTypes.USER);
            vo.setUser(new UserMessage(TOOL_RETURNS_FILE_CONTENT));
            vo.setAttachFiles(sendToLlm);
            writer.sendObject(vo, AgentEventTypes.USER);
        }
    }

    protected static void echoAsyncTasks(AgentActiveRun run, SseSecureWriter writer) {
        List<AsyncTaskItem> asyncTasks = run.collectAsyncTasks();
        if (asyncTasks.isEmpty()) {
            return;
        }
        AiMessageVo vo = new AiMessageVo();
        vo.setType(AgentEventTypes.ECHO_ASYNC_TASKS);
        vo.setEcho_async_tasks(new SystemMessage(TOOL_RESPONSE_ASYNC_TASKS_PROMPT));
        vo.setAsyncTasks(asyncTasks);
        writer.sendObject(vo, AgentEventTypes.ECHO_ASYNC_TASKS);
    }

    protected static void echoSessionRecordsMap(AgentActiveRun run, SseSecureWriter writer) {
        Map<String, String> sessionRecordsMap = run.getSessionRecordsMap();
        if (sessionRecordsMap == null) {
            return;
        }
        // map 非 null 即回显（即使为空，也用于前端同步清空记录）
        writer.sendObject(sessionRecordsMap, AgentEventTypes.ECHO_SESSION_RECORDS_MAP);
    }
}
