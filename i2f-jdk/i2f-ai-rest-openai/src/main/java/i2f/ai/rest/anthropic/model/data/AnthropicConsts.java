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
}
