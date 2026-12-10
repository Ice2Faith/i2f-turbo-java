package i2f.extension.ai.langchain4j8.tool;

import dev.langchain4j.agent.tool.ToolParameters;
import dev.langchain4j.agent.tool.ToolSpecification;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.ToolRawHelper;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.schema.JsonSchema;
import i2f.ai.std.tool.schema.data.FunctionJsonSchema;
import i2f.context.std.IContext;

import java.util.*;

/**
 * @author Ice2Faith
 * @date 2026/3/19 10:56
 * @desc
 */
public class Langchain4j8ToolHelper {

    public static Map<String, Langchain4j8ToolDefinition> parseTools(IContext context) {
        Map<String, ToolRawDefinition> rawMap = ToolRawHelper.parseTools(Langchain4j8JsonSchemaAnnotationResolver.INSTANCE, context);
        Map<String, Langchain4j8ToolDefinition> ret = new LinkedHashMap<>();
        for (Map.Entry<String, ToolRawDefinition> entry : rawMap.entrySet()) {
            ret.put(entry.getKey(), fromRaw(entry.getValue()));
        }
        return ret;
    }

    public static Map<String, Langchain4j8ToolDefinition> parseTools(Collection<Object> beans) {
        Map<String, ToolRawDefinition> rawMap = ToolRawHelper.parseTools(Langchain4j8JsonSchemaAnnotationResolver.INSTANCE, beans);
        Map<String, Langchain4j8ToolDefinition> ret = new LinkedHashMap<>();
        for (Map.Entry<String, ToolRawDefinition> entry : rawMap.entrySet()) {
            ret.put(entry.getKey(), fromRaw(entry.getValue()));
        }
        return ret;
    }

    public static Map<String, Langchain4j8ToolDefinition> parseTools(Object... beans) {
        Map<String, ToolRawDefinition> rawMap = ToolRawHelper.parseTools(Langchain4j8JsonSchemaAnnotationResolver.INSTANCE, beans);
        Map<String, Langchain4j8ToolDefinition> ret = new LinkedHashMap<>();
        for (Map.Entry<String, ToolRawDefinition> entry : rawMap.entrySet()) {
            ret.put(entry.getKey(), fromRaw(entry.getValue()));
        }
        return ret;
    }


    public static List<ToolSpecification> convertTools(Map<String, Langchain4j8ToolDefinition> list) {
        List<ToolSpecification> ret = new ArrayList<>();
        for (Map.Entry<String, Langchain4j8ToolDefinition> entry : list.entrySet()) {
            Langchain4j8ToolDefinition definition = entry.getValue();
            ret.add(definition.getFunction());
        }
        return ret;
    }

    public static List<ToolSpecification> convertTools(Collection<Langchain4j8ToolDefinition> list) {
        List<ToolSpecification> ret = new ArrayList<>();
        for (Langchain4j8ToolDefinition definition : list) {
            ret.add(definition.getFunction());
        }
        return ret;
    }


    public static Langchain4j8ToolDefinition fromRaw(ToolDefinition definition) {
        Langchain4j8ToolDefinition ret = new Langchain4j8ToolDefinition();

        FunctionJsonSchema functionSchema = definition.getJsonSchema();

        Map<String, Object> parametersSchema = functionSchema.getParameters();

        Map<String, Map<String, Object>> langchainProperties = (Map<String, Map<String, Object>>) parametersSchema.get(JsonSchema.SchemaField.PROPERTIES);
        List<String> langchainRequired = (List<String>) parametersSchema.get(JsonSchema.SchemaField.REQUIRED);

        ToolParameters toolParameters = ToolParameters.builder()
                .properties(langchainProperties)
                .required(langchainRequired)
                .build();

        ToolSpecification function = ToolSpecification.builder()
                .name(definition.getName())
                .description(definition.getDescription())
                .parameters(toolParameters)
                .build();

        ret.setFunction(function);
        ret.setRawDefinition(definition);

        return ret;
    }

}
