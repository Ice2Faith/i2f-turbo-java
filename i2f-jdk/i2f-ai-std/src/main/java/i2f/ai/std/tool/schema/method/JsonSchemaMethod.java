package i2f.ai.std.tool.schema.method;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/12/11 8:58
 * @desc
 */
@Data
@NoArgsConstructor
public class JsonSchemaMethod implements BaseMutator<JsonSchemaMethod> {
    protected String name;
    protected String description;
    protected List<JsonSchemaParameter> parameters = new ArrayList<>();

    public JsonSchemaMethod addParameter(JsonSchemaParameter parameter) {
        if (parameters == null) {
            parameters = new ArrayList<>();
        }
        parameters.add(parameter);
        return this;
    }
}
