package i2f.ai.rest.ollama.model.data;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:19
 * @desc
 */
@Data
@NoArgsConstructor
public class OllamaToolMessage implements OllamaMessage, BaseMutator<OllamaToolMessage> {
    protected final String role = OllamaConsts.TOOL;
    protected String content;
    /**
     * 工具名称，Ollama 原生协议通过该字段关联对应的工具调用（部分版本可省略）
     */
    protected String tool_name;

    public OllamaToolMessage(String content, String tool_name) {
        this.content = content;
        this.tool_name = tool_name;
    }

    public OllamaToolMessage(String content) {
        this.content = content;
    }

    @Override
    public String role() {
        return role;
    }

    @Override
    public String content() {
        return content;
    }
}
