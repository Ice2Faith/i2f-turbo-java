package i2f.ai.std.tool.definition.builder;

import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.schema.JsonSchema;
import i2f.ai.std.tool.schema.data.FunctionJsonSchema;
import i2f.ai.std.tool.schema.method.JsonSchemaMethod;
import i2f.ai.std.tool.schema.method.JsonSchemaParameter;
import i2f.invokable.method.IMethod;

import java.util.*;
import java.util.function.Consumer;

/**
 * @author Ice2Faith
 * @date 2027/1/1 15:50
 * @desc 直接创建动态的工具，而不依赖本地方法
 * 适用于lambda等场景
 */
public class ToolRawDefinitionBuilder {
    protected String name;
    protected String description;
    protected List<JsonSchemaParameter> parameters;
    protected List<String> tags;
    protected ToolCallCallback callback;

    public static ToolRawDefinitionBuilder create() {
        return new ToolRawDefinitionBuilder();
    }


    public ToolRawDefinitionBuilder name(String name) {
        this.name = name;
        return this;
    }

    public ToolRawDefinitionBuilder description(String description) {
        this.description = description;
        return this;
    }

    public ToolRawDefinitionBuilder parameters(Collection<JsonSchemaParameter> parameters) {
        if (parameters == null) {
            return this;
        }
        this.parameters = new ArrayList<>(parameters);
        return this;
    }

    public ToolRawDefinitionBuilder addParameter(JsonSchemaParameter parameter) {
        if (parameter == null) {
            return this;
        }
        if (parameters == null) {
            parameters = new ArrayList<>();
        }
        parameters.add(parameter);
        return this;
    }

    public ToolRawDefinitionBuilder addParameter(Consumer<JsonSchemaParameter> consumer) {
        JsonSchemaParameter parameter = new JsonSchemaParameter();
        consumer.accept(parameter);
        return addParameter(parameter);
    }

    public ToolRawDefinitionBuilder tags(List<String> tags) {
        this.tags = tags;
        return this;
    }

    public ToolRawDefinitionBuilder addTags(String... tags) {
        if (this.tags == null) {
            this.tags = new ArrayList<>();
        }
        this.tags.addAll(Arrays.asList(tags));
        return this;
    }

    public ToolRawDefinitionBuilder callback(ToolCallCallback callback) {
        this.callback = callback;
        return this;
    }

    public ToolRawDefinition build() {
        JsonSchemaMethod method = new JsonSchemaMethod();
        method.setName(name);
        method.setDescription(description);
        method.setParameters(new ArrayList<>());
        if (parameters != null) {
            method.getParameters().addAll(parameters);
        }

        List<String> parameterNames = new ArrayList<>();
        FunctionJsonSchema schema = JsonSchema.getFunctionJsonSchema(null, method, parameterNames);

        ToolRawDefinition def = new ToolRawDefinition();
        def.setJsonSchema(schema);
        def.setName(schema.getName());
        def.setDescription(schema.getDescription());
        def.setParameterNames(parameterNames);
        def.setTags(new HashSet<>());
        if (tags != null) {
            def.getTags().addAll(tags);
        }

        IMethod bindMethod = new ToolRawDefinitionMethod(method, callback);

        def.setBindTarget(null);
        def.setBindClass(bindMethod.getDeclaringClass());
        def.setBindMethod(bindMethod);

        return def;
    }


}
