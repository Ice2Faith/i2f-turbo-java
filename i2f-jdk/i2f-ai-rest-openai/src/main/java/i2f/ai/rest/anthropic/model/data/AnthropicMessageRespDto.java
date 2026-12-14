package i2f.ai.rest.anthropic.model.data;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:30
 * @desc
 */
@Data
@NoArgsConstructor
public class AnthropicMessageRespDto implements BaseMutator<AnthropicMessageRespDto> {
    protected String id;
    protected String type;
    protected String role;
    protected String model;
    protected List<AnthropicContentBlock> content;
    protected String stop_reason;
    protected String stop_sequence;
    protected AnthropicUsage usage;
    /**
     * 请求失败时 Anthropic 返回的错误信息
     */
    protected AnthropicError error;
    protected String request_id;
}
