package i2f.ai.std.model.message;

import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/3/25 15:21
 * @desc
 */
public interface AiMessage {
    public enum Type {
        SYSTEM, ASSISTANT, TOOL, USER
    }

    Type type();

    String text();

    Object rawMessage();

    Map<String, Object> metadata();

    /**
     * 深拷贝消息：实现类复制自身持久化字段；transient 的 rawMessage 不复制
     */
    AiMessage copy();
}
