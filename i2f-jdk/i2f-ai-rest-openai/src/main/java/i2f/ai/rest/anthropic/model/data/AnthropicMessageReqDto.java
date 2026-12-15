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
public class AnthropicMessageReqDto implements BaseMutator<AnthropicMessageReqDto> {
    protected String model;
    /**
     * Anthropic Messages API 强制要求 max_tokens 字段
     */
    protected Long max_tokens;
    /**
     * 系统提示语为顶层字段，不属于 messages
     */
    protected String system;
    protected List<AnthropicMessage> messages;
    protected List<AnthropicToolsDefinition> tools;
    /**
     * 是否开启流式响应，非流式场景不设置该字段
     */
    protected Boolean stream;
}
