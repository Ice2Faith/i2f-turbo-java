package i2f.ai.std.tool.delegating;

import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.annotations.Tool;
import i2f.ai.std.tool.annotations.ToolParam;
import i2f.ai.std.tool.annotations.Tools;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import lombok.Data;

/**
 * @author Ice2Faith
 * @date 2026/12/31 15:27
 * @desc invoke_tool 工具定义壳（schema 唯一来源）
 * 仅承担 invoke_tool 固定 JsonSchema 的定义职责（@Tools / @Tool 注解与方法签名），
 * 不内嵌任何业务逻辑，执行逻辑在 InvokeToolDelegateHandler 中，
 * 执行逻辑迭代不影响 invoke_tool 的 tools 定义稳定性（KV Cache 前提）
 */
@Data
@Tools
public class DelegatingInvokeTools {
    public static final String INVOKE_TOOL = "invoke_tool";

    /**
     * 委托调用的工具管理器（应用侧注册时注入）
     */
    protected ToolManager toolManager;

    /**
     * JSON 序列化器（arguments 解析与规范化序列化）
     */
    protected IJsonSerializer serializer = new Json2Serializer();

    @Tool(value = INVOKE_TOOL,
            description = "invoke another tool by tool name",
            tags = {AiTags.AUTO_VALUE, AiTags.READONLY_VALUE})
    public Object invoke_tool(
            @ToolParam(value = "toolName",
                    require = true,
                    description = "")
            String toolName,
            @ToolParam(value = "arguments",
                    description = "")
            Object arguments
    ) throws Throwable {
        // 方法体一行委托处理类，不内嵌业务逻辑
        return new InvokeToolDelegateHandler(toolManager, serializer).invoke(toolName, arguments);
    }
}
