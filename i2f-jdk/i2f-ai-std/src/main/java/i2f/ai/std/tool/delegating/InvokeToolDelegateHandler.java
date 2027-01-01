package i2f.ai.std.tool.delegating;

import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import lombok.Data;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * @author Ice2Faith
 * @date 2026/12/31 16:00
 * @desc invoke_tool 委托调用处理类
 * 承载"参数解析 + schema 校验 + 委托 toolManager 执行"逻辑，
 * 与工具定义壳 DelegatingInvokeTools 分离，
 * 执行逻辑迭代不影响 invoke_tool 的 tools 定义稳定性（KV Cache 前提）
 */
@Data
public class InvokeToolDelegateHandler {
    /**
     * 委托调用的工具管理器
     */
    protected ToolManager toolManager;

    /**
     * JSON 序列化器（arguments 解析与规范化序列化）
     */
    protected IJsonSerializer serializer = new Json2Serializer();

    public InvokeToolDelegateHandler() {
    }

    public InvokeToolDelegateHandler(ToolManager toolManager) {
        this.toolManager = toolManager;
    }

    public InvokeToolDelegateHandler(ToolManager toolManager, IJsonSerializer serializer) {
        this.toolManager = toolManager;
        this.serializer = serializer;
    }

    /**
     * 执行委托调用：校验通过后委托 toolManager 执行
     * 校验失败抛 ValidateException；
     * 执行异常向上抛出，不吞错（fail-safe，由执行器现有 catch 机制反馈模型）
     */
    public Object invoke(String toolName, Object arguments) throws Throwable {
        ToolBaseCallRequest request = parseAndValidate(toolManager, serializer, toolName, arguments);
        return toolManager.callTool(request);
    }

    /**
     * 解析并校验委托调用参数，返回规范化后的真实调用请求
     * 验证规则单一来源：解包（HitlDelegateCallSupport.unwrapAssistant）与执行（invoke）共用
     * 规则：
     * - toolName 必须非空，且不得为 invoke_tool 自身（防自递归）；
     * - 目标工具必须存在于 toolManager；
     * - arguments 兼容 Map / POJO / JSON 字符串三种形态，null 视为空参数；
     * - 参数经 LooseJsonSchemaValidator 按目标工具的 parameters schema 校验；
     * - 校验通过后 arguments 序列化为 JSON 字符串（执行方统一按字符串接收）
     */
    public static ToolBaseCallRequest parseAndValidate(ToolManager toolManager, IJsonSerializer serializer, String toolName, Object arguments) {
        if (toolName == null || toolName.isEmpty()) {
            throw new ValidateException("`" + DelegatingInvokeTools.INVOKE_TOOL + "` require parameter `toolName`");
        }
        if (DelegatingInvokeTools.INVOKE_TOOL.equals(toolName)) {
            throw new ValidateException("not allow delegate invoke `" + DelegatingInvokeTools.INVOKE_TOOL + "` itself");
        }
        if (serializer == null) {
            serializer = new Json2Serializer();
        }
        if (toolManager == null) {
            throw new ValidateException("not found tool `" + toolName + "`");
        }
        ToolDefinition def = null;
        List<ToolDefinition> list = toolManager.listTools();
        for (ToolDefinition item : list) {
            if (item != null && toolName.equals(item.getName())) {
                def = item;
                break;
            }
        }
        if (def == null) {
            throw new ValidateException("not found tool `" + toolName + "`");
        }

        Object params = normalizeArguments(serializer, arguments);
        if (def.getJsonSchema() != null) {
            LooseJsonSchemaValidator.validate(params, def.getJsonSchema().getParameters());
        }

        ToolBaseCallRequest request = new ToolBaseCallRequest();
        request.setId("ivk_" + UUID.randomUUID().toString().replace("-", ""));
        request.setName(toolName);
        request.setArguments(serializer.serialize(params));
        return request;
    }

    /**
     * arguments 形态归一化：
     * null / 空字符串 → 空 Map；
     * JSON 字符串 → 反序列化，必须为 JSON 对象（Map），否则拒绝；
     * Map / POJO → 原样返回（LooseJsonSchemaValidator 同时支持两种对象容器）
     */
    private static Object normalizeArguments(IJsonSerializer serializer, Object arguments) {
        if (arguments == null) {
            return Collections.emptyMap();
        }
        if (arguments instanceof CharSequence) {
            String text = arguments.toString().trim();
            if (text.isEmpty()) {
                return Collections.emptyMap();
            }
            Object parsed;
            try {
                parsed = serializer.deserialize(text);
            } catch (Throwable e) {
                throw new ValidateException("parse `arguments` json error: " + e.getMessage(), e);
            }
            if (parsed == null) {
                return Collections.emptyMap();
            }
            if (!(parsed instanceof Map)) {
                throw new ValidateException("require `arguments` be a JSON object, but found " + parsed.getClass().getSimpleName() + " type");
            }
            return parsed;
        }
        return arguments;
    }
}
