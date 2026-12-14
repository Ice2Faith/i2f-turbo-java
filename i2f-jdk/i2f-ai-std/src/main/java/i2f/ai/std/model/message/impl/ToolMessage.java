package i2f.ai.std.model.message.impl;

import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/3/25 15:23
 * @desc
 */
@Data
@NoArgsConstructor
public class ToolMessage implements AiMessage, BaseMutator<ToolMessage> {
    protected String id;
    protected String text;
    protected ToolCallRequest request;
    protected transient Object rawMessage;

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
    public ToolMessage copy() {
        ToolMessage ret = new ToolMessage(id, text);
        ret.setRequest(request == null ? null : request.copy());
        return ret;
    }
}
