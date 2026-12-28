package i2f.ai.std.model.message.impl;

import i2f.ai.std.model.message.AiMessage;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.HashMap;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/3/25 15:22
 * @desc
 */
@Data
@NoArgsConstructor
public class SystemMessage implements AiMessage, BaseMutator<SystemMessage> {
    protected final String type = Type.SYSTEM.name();
    protected String text;
    protected transient Object rawMessage;
    protected Map<String, Object> metadata;

    public SystemMessage(String text) {
        this.text = text;
    }

    @Override
    public Type type() {
        return Type.SYSTEM;
    }

    @Override
    public String text() {
        return text;
    }

    @Override
    public Object rawMessage() {
        return rawMessage;
    }

    @Override
    public Map<String, Object> metadata() {
        return metadata;
    }

    @Override
    public SystemMessage copy() {
        SystemMessage ret = new SystemMessage(text);
        if (metadata != null) {
            ret.setMetadata(new HashMap<>(metadata));
        }
        return ret;
    }
}
