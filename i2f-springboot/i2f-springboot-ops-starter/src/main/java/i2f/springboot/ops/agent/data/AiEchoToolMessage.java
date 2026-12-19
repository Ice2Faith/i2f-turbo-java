package i2f.springboot.ops.agent.data;

import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Agent 工具结果回显载体（基座消息语义）
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 工具结果回显载体
 */
@Data
@NoArgsConstructor
public class AiEchoToolMessage implements BaseMutator<AiEchoToolMessage> {
    /**
     * 工具结果消息
     */
    protected ToolMessage message;
    /**
     * 对应的工具调用请求
     */
    protected ToolCallRequest call;
    /**
     * 回显文本（由 {@link #createText()} 生成）
     */
    protected String text;

    /**
     * 创建工具结果回显载体，并生成回显文本
     *
     * @param message 工具结果消息（可为 null）
     * @param call    工具调用请求（可为 null）
     */
    public AiEchoToolMessage(ToolMessage message, ToolCallRequest call) {
        this.message = message;
        this.call = call;
        this.text = createText();
    }

    /**
     * 按 call_id / function_name / call_result 格式生成回显文本并回填到 {@link #text}
     *
     * @return 回显文本
     */
    public String createText() {
        String callId = message == null ? null : message.getId();
        String functionName = call == null ? null : call.getName();
        String callResult = message == null ? null : message.getText();
        this.text = "call_id=" + callId + "\n"
                + "function_name=" + functionName + "\n"
                + "call_result=" + callResult;
        return this.text;
    }
}
