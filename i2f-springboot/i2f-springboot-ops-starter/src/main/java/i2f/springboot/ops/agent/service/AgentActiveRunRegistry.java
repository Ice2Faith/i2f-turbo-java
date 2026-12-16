package i2f.springboot.ops.agent.service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 运行期临时 ActiveRun 注册表
 * <p>
 * 仅保存当前正在驱动中的请求上下文，请求结束即注销；
 * 用于 /interject 与 /cancel 临时定位运行中的请求。
 * sessionId 仅作为前端会话标识，需通过白名单校验，防止注入与资源耗尽。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc ActiveRun 注册表
 */
public class AgentActiveRunRegistry {

    /**
     * sessionId 白名单：1~128 位字母、数字、下划线、连字符
     */
    public static final String SESSION_ID_PATTERN = "^[A-Za-z0-9_-]{1,128}$";

    private static final Pattern SESSION_ID_REGEX = Pattern.compile(SESSION_ID_PATTERN);

    private static final Map<String, AgentActiveRun> RUNS = new ConcurrentHashMap<>();

    private AgentActiveRunRegistry() {
    }

    public static boolean isValidSessionId(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) {
            return false;
        }
        return SESSION_ID_REGEX.matcher(sessionId).matches();
    }

    public static String requireValidSessionId(String sessionId) {
        if (!isValidSessionId(sessionId)) {
            throw new IllegalArgumentException("invalid sessionId!");
        }
        return sessionId;
    }

    /**
     * 登记运行上下文（同一 sessionId 正在运行时拒绝）
     */
    public static AgentActiveRun register(AgentActiveRun run) {
        if (run == null) {
            throw new IllegalArgumentException("active run must not be null!");
        }
        String sessionId = requireValidSessionId(run.getSessionId());
        AgentActiveRun prev = RUNS.putIfAbsent(sessionId, run);
        if (prev != null) {
            throw new IllegalStateException("session is already running: " + sessionId);
        }
        run.markRunning();
        return run;
    }

    /**
     * 注销运行上下文（仅同一实例才移除，避免误删后续请求）
     */
    public static boolean unregister(String sessionId, AgentActiveRun run) {
        if (sessionId == null || run == null) {
            return false;
        }
        return RUNS.remove(sessionId, run);
    }

    /**
     * 查询运行上下文
     */
    public static AgentActiveRun get(String sessionId) {
        if (!isValidSessionId(sessionId)) {
            return null;
        }
        return RUNS.get(sessionId);
    }

    /**
     * 取消运行中的请求（中断驱动线程）
     *
     * @return true 表示找到了运行中的请求并发起了中断
     */
    public static boolean cancel(String sessionId) {
        AgentActiveRun run = get(sessionId);
        if (run == null) {
            return false;
        }
        return run.interruptDriver();
    }

    public static int size() {
        return RUNS.size();
    }
}
