package i2f.ai.rest.ollama.model.data;

import i2f.ai.std.tool.schema.data.FunctionJsonSchema;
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
public class OllamaToolsDefinition implements BaseMutator<OllamaToolsDefinition> {
    protected String type = OllamaConsts.FUNCTION;
    protected FunctionJsonSchema function;

    public OllamaToolsDefinition(FunctionJsonSchema function) {
        this.function = function;
    }
}
