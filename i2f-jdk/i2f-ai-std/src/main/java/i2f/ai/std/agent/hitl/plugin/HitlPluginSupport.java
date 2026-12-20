package i2f.ai.std.agent.hitl.plugin;

import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.internal.HitlEventEmitter;

/**
 * 插件执行异常处理工具
 * <p>
 * 变换/决策类：默认 fail-fast，插件声明 failOpen 时降级忽略；
 * 观察类：调用方隔离异常并通过 echo_error 上报，不影响主流程。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 插件异常分级处理
 */
public class HitlPluginSupport {

    public static RuntimeException toRuntime(String action, HitlAgentPlugin plugin, Throwable e) {
        if (e instanceof RuntimeException) {
            return (RuntimeException) e;
        }
        if (e instanceof Error) {
            throw (Error) e;
        }
        String name = plugin == null ? "unknown-plugin" : plugin.name();
        return new IllegalStateException("plugin [" + name + "] failed on " + action + ": " + e.getMessage(), e);
    }

    /**
     * 变换/决策类插件异常：failOpen 时忽略返回 true；否则抛出运行时异常
     */
    public static boolean handleOrThrow(String action, HitlAgentPlugin plugin, Throwable e) {
        if (plugin != null && plugin.failOpen()) {
            return true;
        }
        throw toRuntime(action, plugin, e);
    }

    /**
     * 观察类插件异常：隔离并与主流程无关，仅发射 echo_error 便于诊断
     */
    public static void isolateError(HitlAgentSession session, String action, HitlAgentPlugin plugin, Throwable e) {
        String name = plugin == null ? "unknown-plugin" : plugin.name();
        String message = "plugin [" + name + "] error on " + action + ": "
                + e.getClass().getName() + ": " + e.getMessage();
        HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_ERROR, message);
    }

    /**
     * 判断插件是否启用，启用判定异常按变换/决策类规则处理
     */
    public static boolean isEnabled(HitlAgentPlugin plugin, HitlAgentSession session) {
        if (plugin == null) {
            return false;
        }
        try {
            return plugin.enabled(session);
        } catch (Throwable e) {
            // failOpen 时降级为禁用；否则按变换/决策类规则抛出
            handleOrThrow("enabled", plugin, e);
            return false;
        }
    }
}
