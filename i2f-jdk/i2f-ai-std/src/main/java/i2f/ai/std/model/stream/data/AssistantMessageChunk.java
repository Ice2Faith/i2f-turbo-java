package i2f.ai.std.model.stream.data;

import i2f.ai.std.model.message.usage.AiUsage;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/12/15 16:45
 * @desc
 */
@Data
@NoArgsConstructor
public class AssistantMessageChunk {
    protected String text;
    protected String thinking;
    protected String finishReason;
    protected List<ToolCallRequestChunk> toolCallRequestList;
    protected AiUsage usage;
}
