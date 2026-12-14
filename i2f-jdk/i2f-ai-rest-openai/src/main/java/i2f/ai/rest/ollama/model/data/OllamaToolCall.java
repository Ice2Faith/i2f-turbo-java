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
public class OllamaToolCall implements BaseMutator<OllamaToolCall> {
    /**
     * Ollama 原生协议通常不返回 id，仅部分版本可能返回，保留用于兼容
     */
    protected String id;
    protected OllamaToolCallFunction function;

    public OllamaToolCall(OllamaToolCallFunction function) {
        this.function = function;
    }
}
