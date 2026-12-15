package i2f.ai.rest.anthropic.model.data;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:30
 * @desc
 */
public interface AnthropicConsts {
    String USER = "user";
    String ASSISTANT = "assistant";

    String CONTENT_TYPE_TEXT = "text";
    String CONTENT_TYPE_THINKING = "thinking";
    String CONTENT_TYPE_TOOL_USE = "tool_use";
    String CONTENT_TYPE_TOOL_RESULT = "tool_result";

    String STOP_REASON_TOOL_USE = "tool_use";

    /**
     * 流式 SSE 事件类型
     */
    String STREAM_EVENT_MESSAGE_START = "message_start";
    String STREAM_EVENT_CONTENT_BLOCK_START = "content_block_start";
    String STREAM_EVENT_CONTENT_BLOCK_DELTA = "content_block_delta";
    String STREAM_EVENT_CONTENT_BLOCK_STOP = "content_block_stop";
    String STREAM_EVENT_MESSAGE_DELTA = "message_delta";
    String STREAM_EVENT_MESSAGE_STOP = "message_stop";
    String STREAM_EVENT_PING = "ping";
    String STREAM_EVENT_ERROR = "error";

    /**
     * content_block_delta 的增量类型
     */
    String DELTA_TYPE_TEXT = "text_delta";
    String DELTA_TYPE_THINKING = "thinking_delta";
    String DELTA_TYPE_SIGNATURE = "signature_delta";
    String DELTA_TYPE_INPUT_JSON = "input_json_delta";
}
