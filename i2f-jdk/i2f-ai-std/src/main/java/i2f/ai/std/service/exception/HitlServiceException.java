package i2f.ai.std.service.exception;

import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.service.core.HitlServiceToolManager;
import i2f.ai.std.service.proxy.HitlServiceDynamicProxyHandler;

/**
 * Hitl 声明式服务异常
 * <p>
 * 抛出时携带运行现场对象，便于定位原因：
 * <ul>
 *     <li>{@link #getSession()}：HitlAgentSession 会话数据面</li>
 *     <li>{@link #getProxyHandler()}：HitlServiceDynamicProxyHandler 代理处理器</li>
 *     <li>{@link #getToolManager()}：HitlServiceToolManager 请求级工具管理器</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Hitl 声明式服务异常
 */
public class HitlServiceException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    protected final HitlAgentSession session;
    protected final HitlServiceDynamicProxyHandler proxyHandler;
    protected final HitlServiceToolManager toolManager;

    public HitlServiceException(String message,
                                HitlAgentSession session,
                                HitlServiceDynamicProxyHandler proxyHandler,
                                HitlServiceToolManager toolManager) {
        super(message);
        this.session = session;
        this.proxyHandler = proxyHandler;
        this.toolManager = toolManager;
    }

    public HitlServiceException(String message,
                                Throwable cause,
                                HitlAgentSession session,
                                HitlServiceDynamicProxyHandler proxyHandler,
                                HitlServiceToolManager toolManager) {
        super(message, cause);
        this.session = session;
        this.proxyHandler = proxyHandler;
        this.toolManager = toolManager;
    }

    public HitlAgentSession getSession() {
        return session;
    }

    public HitlServiceDynamicProxyHandler getProxyHandler() {
        return proxyHandler;
    }

    public HitlServiceToolManager getToolManager() {
        return toolManager;
    }
}
