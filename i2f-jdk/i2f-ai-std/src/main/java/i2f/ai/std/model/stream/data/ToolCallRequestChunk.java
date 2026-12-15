package i2f.ai.std.model.stream.data;

import i2f.ai.std.tool.ToolBaseCallRequest;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/15 16:44
 * @desc
 */
@Data
@NoArgsConstructor
public class ToolCallRequestChunk extends ToolBaseCallRequest {
    protected int index;
}
