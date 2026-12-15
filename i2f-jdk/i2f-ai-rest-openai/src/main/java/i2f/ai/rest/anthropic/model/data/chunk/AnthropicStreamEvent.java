package i2f.ai.rest.anthropic.model.data.chunk;

import i2f.ai.rest.anthropic.model.data.AnthropicContentBlock;
import i2f.ai.rest.anthropic.model.data.AnthropicError;
import i2f.ai.rest.anthropic.model.data.AnthropicMessageRespDto;
import i2f.ai.rest.anthropic.model.data.AnthropicUsage;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/15 22:10
 * @desc Anthropic /v1/messages 流式 SSE 事件（data 行中的 JSON）
 */
@Data
@NoArgsConstructor
public class AnthropicStreamEvent implements BaseMutator<AnthropicStreamEvent> {
    protected String type;
    /**
     * message_start 事件携带的初始消息体
     */
    protected AnthropicMessageRespDto message;
    /**
     * content_block_start / content_block_delta / content_block_stop 事件对应的内容块序号
     */
    protected Integer index;
    /**
     * content_block_start 事件携带的起始内容块
     */
    protected AnthropicContentBlock content_block;
    /**
     * content_block_delta / message_delta 事件携带的增量内容
     */
    protected AnthropicStreamDelta delta;
    /**
     * message_delta 事件携带的用量信息（output_tokens 为累计值）
     */
    protected AnthropicUsage usage;
    /**
     * error 事件携带的错误信息
     */
    protected AnthropicError error;
}
