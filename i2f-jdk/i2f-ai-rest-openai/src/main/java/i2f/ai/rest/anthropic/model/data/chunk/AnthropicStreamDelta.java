package i2f.ai.rest.anthropic.model.data.chunk;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/15 22:10
 * @desc Anthropic 流式事件的 delta 结构（content_block_delta 与 message_delta 共用）
 */
@Data
@NoArgsConstructor
public class AnthropicStreamDelta implements BaseMutator<AnthropicStreamDelta> {
    /**
     * content_block_delta 的增量类型：text_delta / thinking_delta / signature_delta / input_json_delta
     */
    protected String type;
    protected String text;
    protected String thinking;
    protected String signature;
    /**
     * input_json_delta 时工具调用参数的 JSON 片段
     */
    protected String partial_json;
    /**
     * message_delta 时的结束原因，例如 end_turn / max_tokens / tool_use
     */
    protected String stop_reason;
    protected String stop_sequence;
}
