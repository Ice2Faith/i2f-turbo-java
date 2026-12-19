package i2f.springboot.ops.agent.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import i2f.springboot.ops.agent.data.AgentEventTypes;
import i2f.springboot.ops.common.OpsSecureReturn;
import i2f.springboot.ops.common.OpsSecureTransfer;
import i2f.springboot.ops.common.OpsTimeCounter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SSE 安全写出器
 * <p>
 * 统一封装 SSE 响应信封：
 * <ul>
 *     <li>数据事件：{@code OpsSecureReturn.success(data)} 且附带 {@code attrs.type}</li>
 *     <li>加密模式：payload 经 {@link OpsSecureTransfer#success(Object)} 加密</li>
 *     <li>明文模式：直接使用 {@link OpsSecureReturn#success(Object)}</li>
 *     <li>结束标记：[DONE] 统一按加密开关输出</li>
 *     <li>错误信封：code=500，无 type 属性</li>
 * </ul>
 * 所有写操作串行化，避免多线程并发写 SseEmitter 导致交错。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc SSE 安全写出器
 */
@Slf4j
public class SseSecureWriter {

    /**
     * 目标 SSE 输出端点
     */
    private final SseEmitter emitter;
    /**
     * ops 安全传输器（加密/解密信封）
     */
    private final OpsSecureTransfer transfer;
    /**
     * JSON 序列化器
     */
    private final ObjectMapper objectMapper;
    /**
     * 是否加密输出（true 使用 {@link OpsSecureTransfer} 加密，false 使用明文信封）
     */
    private final boolean encryptOutput;

    /**
     * 写操作互斥锁，保证所有 SSE 写出串行化
     */
    private final Object sendLock = new Object();
    /**
     * 是否已关闭（写失败或已 complete，关闭后不再写出）
     */
    private volatile boolean closed = false;
    /**
     * 是否已调用 complete/completeWithError（保证完成操作幂等）
     */
    private volatile boolean completed = false;

    /**
     * 创建 SSE 安全写出器
     *
     * @param emitter       SSE 输出端点
     * @param transfer      安全传输器
     * @param objectMapper  JSON 序列化器，不能为 null
     * @param encryptOutput 是否加密输出
     * @throws IllegalArgumentException objectMapper 为 null 时抛出
     */
    public SseSecureWriter(SseEmitter emitter,
                           OpsSecureTransfer transfer,
                           ObjectMapper objectMapper,
                           boolean encryptOutput) {
        if (objectMapper == null) {
            throw new IllegalArgumentException("objectMapper must not be null!");
        }
        this.emitter = emitter;
        this.transfer = transfer;
        this.objectMapper = objectMapper;
        this.encryptOutput = encryptOutput;
    }

    /**
     * 是否加密输出
     *
     * @return true 表示加密输出
     */
    public boolean isEncryptOutput() {
        return encryptOutput;
    }

    /**
     * 是否已关闭
     *
     * @return true 表示已关闭
     */
    public boolean isClosed() {
        return closed;
    }

    /**
     * 发送对象事件：先序列化为 JSON 字符串，再包装为 data 字符串发送
     *
     * @param obj  事件对象
     * @param type 事件类型（写入 attrs.type，可为空）
     * @return true 表示发送成功
     */
    public boolean sendObject(Object obj, String type) {
        if (closed || obj == null) {
            return false;
        }
        String text;
        try {
            text = objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            log.warn("serialize sse event error, type=" + type + ", " + e.getMessage(), e);
            return false;
        }
        return sendText(text, type);
    }

    /**
     * 发送原始字符串事件（作为 data 字符串包装）
     *
     * @param text 事件数据字符串
     * @param type 事件类型（写入 attrs.type，可为空）
     * @return true 表示发送成功
     */
    public boolean sendText(String text, String type) {
        if (closed) {
            return false;
        }
        synchronized (sendLock) {
            if (closed) {
                return false;
            }
            try {
                OpsSecureReturn<?> resp = buildSuccess(text);
                if (type != null && !type.isEmpty()) {
                    resp.withAttr("type", type);
                }
                emitter.send(objectMapper.writeValueAsString(resp));
                return true;
            } catch (Throwable e) {
                closed = true;
                log.warn("send sse event error, type=" + type + ", " + e.getMessage(), e);
                return false;
            }
        }
    }

    /**
     * 发送错误信封（code=500，不附带 type 属性）
     */
    public boolean sendError(String message) {
        if (closed) {
            return false;
        }
        synchronized (sendLock) {
            if (closed) {
                return false;
            }
            try {
                OpsSecureReturn<?> resp;
                if (encryptOutput) {
                    // 驱动线程可能运行在共享线程池上，未调用过 OpsTimeCounter.begin() 时 end() 会 NPE
                    OpsTimeCounter.begin();
                    resp = transfer.error(message);
                } else {
                    resp = OpsSecureReturn.error(message);
                }
                emitter.send(objectMapper.writeValueAsString(resp));
                return true;
            } catch (Throwable e) {
                closed = true;
                log.warn("send sse error envelope failed: " + e.getMessage(), e);
                return false;
            }
        }
    }

    /**
     * 发送异常错误信封（code=500，不附带 type 属性）
     */
    public boolean sendError(Throwable e) {
        if (closed) {
            return false;
        }
        synchronized (sendLock) {
            if (closed) {
                return false;
            }
            try {
                OpsSecureReturn<?> resp;
                if (encryptOutput) {
                    // 驱动线程可能运行在共享线程池上，未调用过 OpsTimeCounter.begin() 时 end() 会 NPE
                    OpsTimeCounter.begin();
                    resp = transfer.error(e);
                } else {
                    resp = OpsSecureReturn.error(e);
                }
                emitter.send(objectMapper.writeValueAsString(resp));
                return true;
            } catch (Throwable ex) {
                closed = true;
                log.warn("send sse error envelope failed: " + ex.getMessage(), ex);
                return false;
            }
        }
    }

    /**
     * 发送流结束标记 [DONE]（统一按加密开关输出）
     */
    public boolean sendDone() {
        return sendText(AgentEventTypes.SSE_DONE, null);
    }

    /**
     * 结束 SSE 输出（关闭写出并调用 emitter.complete()，幂等）
     */
    public void complete() {
        synchronized (sendLock) {
            closed = true;
            if (completed) {
                return;
            }
            completed = true;
            try {
                emitter.complete();
            } catch (Throwable e) {
                log.warn("complete sse emitter error: " + e.getMessage(), e);
            }
        }
    }

    /**
     * 以错误结束 SSE 输出（关闭写出并调用 emitter.completeWithError(e)，幂等）
     *
     * @param e 结束异常
     */
    public void completeWithError(Throwable e) {
        synchronized (sendLock) {
            closed = true;
            if (completed) {
                return;
            }
            completed = true;
            try {
                emitter.completeWithError(e);
            } catch (Throwable ex) {
                log.warn("complete sse emitter with error failed: " + ex.getMessage(), ex);
            }
        }
    }

    protected OpsSecureReturn<?> buildSuccess(String text) throws Exception {
        if (encryptOutput) {
            // 驱动线程可能运行在共享线程池上，未调用过 OpsTimeCounter.begin() 时 end() 会 NPE
            OpsTimeCounter.begin();
            return transfer.success(text);
        }
        return OpsSecureReturn.success(text);
    }
}
