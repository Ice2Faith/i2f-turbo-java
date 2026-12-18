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
    protected ToolMessage message;
    protected ToolCallRequest call;
    protected String text;

    public AiEchoToolMessage(ToolMessage message, ToolCallRequest call) {
        this.message = message;
        this.call = call;
        this.text = createText();
    }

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
