package i2f.ai.rest.ollama.model.data;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:19
 * @desc 注意：Ollama 原生协议中 arguments 是 JSON 对象（Map），而不是 OpenAI 中的 JSON 字符串
 */
@Data
@NoArgsConstructor
public class OllamaToolCallFunction implements BaseMutator<OllamaToolCallFunction> {
    protected String name;
    protected Map<String, Object> arguments;

    public OllamaToolCallFunction(String name, Map<String, Object> arguments) {
        this.name = name;
        this.arguments = arguments;
    }
}
