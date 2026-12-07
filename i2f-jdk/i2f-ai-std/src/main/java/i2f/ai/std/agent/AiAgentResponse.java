package i2f.ai.std.agent;

import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/3/25 15:20
 * @desc
 */
@Data
@NoArgsConstructor
public class AiAgentResponse implements BaseMutator<AiAgentResponse> {
    protected List<AiMessage> messageList;
    protected List<ToolDefinition> toolList;
    protected AiAgentContext context;

    public AiMessage last() {
        if (messageList == null || messageList.isEmpty()) {
            return null;
        }
        return messageList.get(messageList.size() - 1);
    }
}
