package i2f.ai.std.tool.delegating;

import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.annotations.Tool;
import i2f.ai.std.tool.annotations.ToolParam;
import i2f.ai.std.tool.annotations.Tools;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * @author Ice2Faith
 * @date 2026/12/31 15:27
 * @desc
 */
@Tools
public class DelegatingInvokeTools {
    public static final String INVOKE_TOOL = "invoke_tool";

    protected ToolManager toolManager;
    protected IJsonSerializer serializer = new Json2Serializer();

    @Tool(value = INVOKE_TOOL,
            description = "invoke another tool by tool name",
            tags = AiTags.AUTO_VALUE)
    public Object invoke_tool(
            @ToolParam(value = "toolName",
                    require = true,
                    description = "")
            String toolName,
            @ToolParam(value = "arguments",
                    description = "")
            Object arguments
    ) throws Throwable {
        if (toolName == null || toolName.isEmpty()) {
            throw new IllegalArgumentException("`" + INVOKE_TOOL + "` require parameter `toolName`");
        }
        if (arguments == null) {
            arguments = Collections.emptyMap();
        }
        ToolDefinition def = null;
        List<ToolDefinition> list = toolManager.listTools();
        for (ToolDefinition item : list) {
            if (item.getName().equals(toolName)) {
                def = item;
                break;
            }
        }
        if (def == null) {
            throw new IllegalArgumentException("not found tool `" + toolName + "`");
        }
        try {
            LooseJsonSchemaValidator.validate(arguments, def.getJsonSchema().getParameters());
        } catch (Throwable e) {
            if (e instanceof ValidateException) {
                throw e;
            }
        }
        ToolBaseCallRequest request = new ToolBaseCallRequest();
        request.setId("ivk_" + UUID.randomUUID().toString().replace("-", ""));
        request.setName(toolName);
        request.setArguments(serializer.serialize(arguments));
        return toolManager.callTool(request);
    }
}
