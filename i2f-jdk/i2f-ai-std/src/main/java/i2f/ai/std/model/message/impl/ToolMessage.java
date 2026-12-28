package i2f.ai.std.model.message.impl;

import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.HashMap;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/3/25 15:23
 * @desc
 */
@Data
@NoArgsConstructor
public class ToolMessage implements AiMessage, BaseMutator<ToolMessage> {
    protected final String type = Type.TOOL.name();
    protected String id;
    protected String text;
    protected ToolCallRequest request;
    protected transient Object rawMessage;
    protected Map<String, Object> metadata;

    public ToolMessage(String text) {
        this.text = text;
    }

    public ToolMessage(String id, String text) {
        this.id = id;
        this.text = text;
    }

    @Override
    public Type type() {
        return Type.TOOL;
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
    public ToolMessage copy() {
        ToolMessage ret = new ToolMessage(id, text);
        ret.setRequest(request == null ? null : request.copy());
        if (metadata != null) {
            ret.setMetadata(new HashMap<>(metadata));
        }
        return ret;
    }
}
