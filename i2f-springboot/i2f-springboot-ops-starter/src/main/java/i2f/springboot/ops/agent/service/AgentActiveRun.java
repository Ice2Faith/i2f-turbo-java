package i2f.springboot.ops.agent.service;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.tools.LocalFileTools;
import i2f.ai.std.tools.TruthStoreTools;
import i2f.springboot.ops.agent.data.AgentEventTypes;
import i2f.springboot.ops.agent.data.AgentOperateDto;
import i2f.springboot.ops.agent.data.AiMessageVo;
import i2f.springboot.ops.agent.support.SseSecureWriter;
import i2f.springboot.ops.ai.async.AsyncTaskItem;
import i2f.springboot.ops.ai.async.AsyncTaskMessage;
import i2f.springboot.ops.ai.tools.TmpFileTools;
import lombok.Getter;

import javax.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 单次请求运行期临时上下文
 * <p>
 * 每 /stream 请求创建一个实例，持有本次请求使用的 HitlAgent（复用已注册实例或新建）/ Session / SSE 写出器，
 * 以及跨事件/工具线程共享的请求级扩展状态。请求结束即丢弃，不做跨请求持久化。
 * 仅在该运行驱动期间登记到 {@link AgentActiveRunRegistry}，用于支持 /interject、/cancel。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc 单次请求运行期上下文
 */
@Getter
public class AgentActiveRun {

    /**
     * 前端会话标识（用于运行中插话、取消定位）
     */
    private final String sessionId;

    /**
     * 本次请求参数
     */
    private final AgentOperateDto req;

    private final LocalFileTools.ContextDto localFileContext;

    private final TruthStoreTools.ContextDto truthStoreContext;

    /**
     * 本次请求使用的 HitlAgent
     */
    private final HitlAgent agent;

    /**
     * 本次请求临时会话
     */
    private final HitlAgentSession session;

    /**
     * SSE 安全写出器
     */
    private final SseSecureWriter writer;

    /**
     * 原始 HTTP 请求（用于工具上下文注入）
     */
    private final HttpServletRequest httpRequest;

    /**
     * 本次请求是否携带（或工具回传）附件
     */
    private final AtomicBoolean hasAttachFiles = new AtomicBoolean(false);

    /**
     * 工具返回的附件消息（原始 FileAttachMessage，便于区分 sendToLlm）
     */
    private final CopyOnWriteArrayList<TmpFileTools.FileAttachMessage> toolFileMessages = new CopyOnWriteArrayList<>();

    /**
     * 工具返回的异步任务消息
     */
    private final CopyOnWriteArrayList<AsyncTaskMessage> asyncTaskMessages = new CopyOnWriteArrayList<>();

    /**
     * 会话记录映射（与工具上下文共享同一实例，工具修改会直接反映）
     */
    private final Map<String, String> sessionRecordsMap;

    /**
     * 插话消息与原始前端消息 VO 的映射（按对象身份匹配，用于 ECHO_INTERJECT 回显原始内容）
     */
    private final Map<HitlMessage, AiMessageVo> interjectMessageMap =
            Collections.synchronizedMap(new IdentityHashMap<>());

    /**
     * 请求开始时间（毫秒）
     */
    private final long startTime = System.currentTimeMillis();

    /**
     * 当前绑定的驱动线程（用于 /cancel 中断阻塞点，如模型读取、工具等待）
     */
    private volatile Thread driverThread;

    /**
     * 创建单次请求运行期上下文
     *
     * @param sessionId         前端会话标识
     * @param req               本次请求参数
     * @param agent             本次请求使用的 HitlAgent
     * @param session           本次请求临时会话
     * @param writer            SSE 安全写出器
     * @param httpRequest       原始 HTTP 请求
     * @param sessionRecordsMap 会话记录映射（与工具上下文共享同一实例）
     */
    public AgentActiveRun(String sessionId,
                          AgentOperateDto req,
                          HitlAgent agent,
                          HitlAgentSession session,
                          SseSecureWriter writer,
                          HttpServletRequest httpRequest,
                          Map<String, String> sessionRecordsMap) {
        this.sessionId = sessionId;
        this.req = req;
        this.agent = agent;
        this.session = session;
        this.writer = writer;
        this.httpRequest = httpRequest;
        this.sessionRecordsMap = sessionRecordsMap;

        this.localFileContext = new LocalFileTools.ContextDto();
        this.localFileContext.setFullAccess(req.isEnableFullAccess());

        this.truthStoreContext = new TruthStoreTools.ContextDto();
        this.truthStoreContext.setTruthContent(req.getTruthContent());
    }

    /**
     * 本次请求是否为会话总结动作（action 为 {@code summary-history}）
     *
     * @return true 表示总结轮请求
     */
    public boolean isSummaryHistoryAction() {
        return req != null && AgentEventTypes.ACTION_SUMMARY_HISTORY.equals(req.getAction());
    }

    /**
     * 登记插话消息与前端原始 VO 的映射（对象身份匹配）
     */
    public void registerInterjectMessage(HitlMessage msg, AiMessageVo vo) {
        if (msg == null || vo == null) {
            return;
        }
        interjectMessageMap.put(msg, vo);
    }

    /**
     * 根据基座回显的 HitlMessage 找回前端原始 VO
     */
    public AiMessageVo findInterjectMessageVo(HitlMessage msg) {
        if (msg == null) {
            return null;
        }
        return interjectMessageMap.get(msg);
    }

    /**
     * 绑定当前驱动线程（与 {@link #unbindDriverThread(Thread)}、{@link #cancel()} 同步，
     * 避免线程归还线程池后仍被误中断）
     */
    public synchronized void bindDriverThread(Thread thread) {
        this.driverThread = thread;
    }

    /**
     * 解绑当前驱动线程（仅当仍是同一线程时解绑）
     */
    public synchronized void unbindDriverThread(Thread thread) {
        if (this.driverThread == thread) {
            this.driverThread = null;
        }
    }

    /**
     * 取消本次运行：置位控制面中断开关并中断驱动线程，以打断阻塞中的模型读取/工具等待；
     * 基座会在检查点或异常处识别为 interrupted 状态
     *
     * @return true 表示已发起取消
     */
    public boolean cancel() {
        HitlAgentContext ctx = session == null ? null : session.getContext();
        if (ctx == null) {
            return false;
        }
        ctx.setInterrupt(true);
        synchronized (this) {
            if (this.driverThread != null) {
                this.driverThread.interrupt();
            }
        }
        return true;
    }

    /**
     * 收集工具返回附件中的 LLM 侧附件（sendToLlm=true）
     */
    public List<TmpFileTools.UploadTmpFileMetadata> collectSendToLlmAttachFiles() {
        List<TmpFileTools.UploadTmpFileMetadata> ret = new java.util.ArrayList<>();
        for (TmpFileTools.FileAttachMessage item : toolFileMessages) {
            if (item == null || !item.isSendToLlm()) {
                continue;
            }
            if (item.getFiles() != null) {
                ret.addAll(item.getFiles());
            }
        }
        return ret;
    }

    /**
     * 收集工具返回附件中的用户侧附件（sendToLlm=false）
     */
    public List<TmpFileTools.UploadTmpFileMetadata> collectSendToUserAttachFiles() {
        List<TmpFileTools.UploadTmpFileMetadata> ret = new java.util.ArrayList<>();
        for (TmpFileTools.FileAttachMessage item : toolFileMessages) {
            if (item == null || item.isSendToLlm()) {
                continue;
            }
            if (item.getFiles() != null) {
                ret.addAll(item.getFiles());
            }
        }
        return ret;
    }

    /**
     * 合并所有异步任务项
     */
    public List<AsyncTaskItem> collectAsyncTasks() {
        List<AsyncTaskItem> ret = new java.util.ArrayList<>();
        for (AsyncTaskMessage item : asyncTaskMessages) {
            if (item == null || item.getList() == null) {
                continue;
            }
            ret.addAll(item.getList());
        }
        return ret;
    }

    /**
     * 清理工具返回附件与异步任务的收集容器（LLM 附件已被消费后调用）
     */
    public void clearCollectedToolMessages() {
        toolFileMessages.clear();
        asyncTaskMessages.clear();
    }
}
