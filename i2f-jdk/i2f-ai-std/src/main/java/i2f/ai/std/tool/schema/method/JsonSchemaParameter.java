package i2f.ai.std.tool.schema.method;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.lang.reflect.Type;

/**
 * @author Ice2Faith
 * @date 2026/12/11 8:54
 * @desc
 */
@Data
@NoArgsConstructor
public class JsonSchemaParameter implements BaseMutator<JsonSchemaParameter> {
    protected String name;
    protected String description;
    protected boolean required;
    protected Type type;
}
