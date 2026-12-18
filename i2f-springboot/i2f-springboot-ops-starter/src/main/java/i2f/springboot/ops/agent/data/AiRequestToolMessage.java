package i2f.springboot.ops.agent.data;

import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Agent 工具请求回显载体（基座消息语义）
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 工具请求回显载体
 */
@Data
@NoArgsConstructor
public class AiRequestToolMessage implements BaseMutator<AiRequestToolMessage> {
    protected ToolCallRequest call;
    protected String text;

    public AiRequestToolMessage(ToolCallRequest call) {
        this.call = call;
        this.text = createText();
    }

    public String createText() {
        String callId = call == null ? null : call.getId();
        String functionName = call == null ? null : call.getName();
        String arguments = call == null ? null : call.getArguments();
        this.text = "call_id=" + callId + "\n"
                + "function_name=" + functionName + "\n"
                + "arguments=" + arguments;
        return this.text;
    }
}
