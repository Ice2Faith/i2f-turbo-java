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
    /**
     * 工具调用请求
     */
    protected ToolCallRequest call;
    /**
     * 回显文本（由 {@link #createText()} 生成）
     */
    protected String text;

    /**
     * 创建工具请求回显载体，并生成回显文本
     *
     * @param call 工具调用请求（可为 null）
     */
    public AiRequestToolMessage(ToolCallRequest call) {
        this.call = call;
        this.text = createText();
    }

    /**
     * 按 call_id / function_name / arguments 格式生成回显文本并回填到 {@link #text}
     *
     * @return 回显文本
     */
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
