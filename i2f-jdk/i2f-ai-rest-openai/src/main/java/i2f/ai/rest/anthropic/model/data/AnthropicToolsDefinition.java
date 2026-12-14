package i2f.ai.rest.anthropic.model.data;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:30
 * @desc Anthropic 的 tool 定义为平铺结构：name + description + input_schema（非 OpenAI 的 function 嵌套）
 */
@Data
@NoArgsConstructor
public class AnthropicToolsDefinition implements BaseMutator<AnthropicToolsDefinition> {
    protected String name;
    protected String description;
    protected Map<String, Object> input_schema;

    public AnthropicToolsDefinition(String name, String description, Map<String, Object> input_schema) {
        this.name = name;
        this.description = description;
        this.input_schema = input_schema;
    }
}
