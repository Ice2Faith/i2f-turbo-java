package i2f.ai.std.model.message.impl;

import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/3/25 15:22
 * @desc
 */
@Data
@NoArgsConstructor
public class AssistantMessage implements AiMessage, BaseMutator<AssistantMessage> {
    protected String text;
    protected String thinking;
    protected FinishReason finishReason;
    protected List<ToolCallRequest> toolCallRequestList;
    protected AiUsage usage;
    protected transient Object rawMessage;

    public static enum FinishReason {
        STOP, TOOL_CALL
    }

    public AssistantMessage(String text) {
        this.text = text;
    }

    public AssistantMessage(String text, FinishReason finishReason) {
        this.text = text;
        this.finishReason = finishReason;
    }

    @Override
    public Type type() {
        return Type.ASSISTANT;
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
    public AssistantMessage copy() {
        AssistantMessage ret = new AssistantMessage();
        ret.setText(text);
        ret.setThinking(thinking);
        ret.setFinishReason(finishReason);
        ret.setUsage(new AiUsage());
        if (usage != null) {
            ret.getUsage().setInputTokens(usage.getInputTokens());
            ret.getUsage().setOutputTokens(usage.getOutputTokens());
            ret.getUsage().setTotalTokens(usage.getTotalTokens());
        }
        if (toolCallRequestList != null) {
            List<ToolCallRequest> calls = new ArrayList<>(toolCallRequestList.size());
            for (ToolCallRequest call : toolCallRequestList) {
                calls.add(call == null ? null : call.copy());
            }
            ret.setToolCallRequestList(calls);
        }
        return ret;
    }
}
