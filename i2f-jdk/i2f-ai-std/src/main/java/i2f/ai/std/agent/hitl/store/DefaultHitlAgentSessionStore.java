package i2f.ai.std.agent.hitl.store;

import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.io.stream.StreamUtil;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import i2f.std.consts.StdConst;
import lombok.Getter;

import java.io.File;
import java.io.IOException;
import java.util.regex.Pattern;

/**
 * HitlAgent 会话持久化存储的默认文件系统实现
 * <p>
 * 存储路径：{@code StdConst.RUNTIME_PERSIST_DIR/agent-sessions/{sessionId}/data.json}（UTF-8 JSON）。
 * 直接将 {@link HitlAgentSession} 非 transient 字段整体 JSON 序列化 / 反序列化。
 * <p>
 * 注意：运行时接线字段（running / mutex / eventConsumers / pendingMessageActionMap）与
 * {@code ToolRawDefinition} 的绑定字段（bindMethod / bindClass / bindTarget）为 transient，
 * 不随文件保留；控制面中的接口/Class 类型字段（如 toolCallApprovalStrategy、extraToolList、
 * structureResultType）无法由 JSON 还原，恢复后如需使用这些能力，应由使用方重新注入配置。
 * 恢复后的集合/映射容器类型由驱动入口的 {@code ensureRuntime} 归一化。
 *
 * @author Ice2Faith
 * @date 2026/12/14
 * @desc 默认文件系统会话存储
 */
@Getter
public class DefaultHitlAgentSessionStore implements HitlAgentSessionStore {

    /**
     * 会话存储根目录名（位于 StdConst 持久化目录下）
     */
    public static final String SESSION_BASE_DIR_NAME = "agent-sessions";

    /**
     * 默认会话存储根目录
     */
    public static final String DEFAULT_BASE_DIR = StdConst.RUNTIME_PERSIST_DIR + "/" + SESSION_BASE_DIR_NAME;

    /**
     * 单会话数据文件名
     */
    public static final String DATA_FILE_NAME = "data.json";

    /**
     * 会话标识白名单：防止路径穿越等非法字符进入文件路径
     */
    protected static final Pattern SESSION_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]+$");

    protected final File baseDir;
    protected final IJsonSerializer jsonSerializer;

    public DefaultHitlAgentSessionStore() {
        this(new File(DEFAULT_BASE_DIR));
    }

    public DefaultHitlAgentSessionStore(File baseDir) {
        this(baseDir, new Json2Serializer());
    }

    public DefaultHitlAgentSessionStore(File baseDir, IJsonSerializer jsonSerializer) {
        if (baseDir == null) {
            throw new IllegalArgumentException("baseDir must not be null!");
        }
        if (jsonSerializer == null) {
            throw new IllegalArgumentException("jsonSerializer must not be null!");
        }
        this.baseDir = baseDir;
        this.jsonSerializer = jsonSerializer;
    }

    /**
     * 解析会话目录：{baseDir}/{sessionId}
     */
    public File resolveSessionDir(String sessionId) {
        return new File(baseDir, normalizeSessionId(sessionId));
    }

    /**
     * 解析会话数据文件：{baseDir}/{sessionId}/data.json
     */
    public File resolveSessionFile(String sessionId) {
        return new File(resolveSessionDir(sessionId), DATA_FILE_NAME);
    }

    /**
     * 校验会话标识：非空且仅允许字母、数字、下划线、连字符（与 UUID 生成格式兼容）
     */
    protected String normalizeSessionId(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) {
            throw new IllegalArgumentException("sessionId must not be empty!");
        }
        if (!SESSION_ID_PATTERN.matcher(sessionId).matches()) {
            throw new IllegalArgumentException("invalid sessionId, only [A-Za-z0-9_-] allowed: " + sessionId);
        }
        return sessionId;
    }

    @Override
    public void store(HitlAgentSession session) {
        if (session == null) {
            throw new IllegalArgumentException("session must not be null!");
        }
        String sessionId = session.getSessionId();
        if (sessionId == null || sessionId.isEmpty()) {
            sessionId = HitlAgentSession.newSessionId();
            session.setSessionId(sessionId);
        }

        File dataFile = resolveSessionFile(sessionId);
        File sessionDir = dataFile.getParentFile();
        if (sessionDir != null && !sessionDir.exists() && !sessionDir.mkdirs()) {
            throw new IllegalStateException("cannot create session directory: " + sessionDir.getAbsolutePath());
        }

        String json = jsonSerializer.serialize(session);
        try {
            StreamUtil.writeString(json, dataFile);
        } catch (IOException e) {
            throw new IllegalStateException("store session failed, sessionId=" + sessionId
                    + ", file=" + dataFile.getAbsolutePath(), e);
        }
    }

    @Override
    public HitlAgentSession load(String sessionId) {
        File dataFile = resolveSessionFile(sessionId);
        if (!dataFile.isFile()) {
            return null;
        }

        String json;
        try {
            json = StreamUtil.readString(dataFile);
        } catch (IOException e) {
            throw new IllegalStateException("read session failed, sessionId=" + sessionId
                    + ", file=" + dataFile.getAbsolutePath(), e);
        }
        if (json == null || json.trim().isEmpty()) {
            return null;
        }

        HitlAgentSession session;
        try {
            session = (HitlAgentSession) jsonSerializer.deserialize(json, HitlAgentSession.class);
        } catch (Exception e) {
            throw new IllegalStateException("deserialize session failed, sessionId=" + sessionId
                    + ", file=" + dataFile.getAbsolutePath(), e);
        }
        if (session == null) {
            return null;
        }
        if (session.getSessionId() == null || session.getSessionId().isEmpty()) {
            session.setSessionId(sessionId);
        }
        return session;
    }
}
