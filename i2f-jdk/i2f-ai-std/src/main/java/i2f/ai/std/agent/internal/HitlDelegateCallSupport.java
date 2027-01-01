package i2f.ai.std.agent.internal;

import i2f.ai.std.agent.HitlAgentContext;
import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.agent.plugin.HitlTurnContext;
import i2f.ai.std.agent.plugin.prompt.PromptSection;
import i2f.ai.std.agent.plugin.prompt.PromptSlot;
import i2f.ai.std.agent.plugin.prompt.PromptSlotType;
import i2f.ai.std.agent.plugin.prompt.StdPromptSlot;
import i2f.ai.std.agent.runtime.HitlRuntimeContext;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.delegating.DelegatingInvokeTools;
import i2f.ai.std.tool.delegating.InvokeToolDelegateHandler;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import i2f.serialize.str.json.impl.JsonGenerator;
import i2f.xml.XmlUtil;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 委托调用支持（enableDelegateCall 改造的单一收口，无状态静态工具类）
 * <p>
 * 承载：固定工具判定 / 槽位类型辅助 / 解包（invoke_tool → 真实工具）/ 封包与 tools 重写 /
 * 动态尾部消息构建；封包与解包规范化统一使用独立 ordered {@link Json2Serializer} 实例
 * （键字典序字节稳定，与环境的 runtime.jsonSerializer() 完全隔离）。
 *
 * @author Ice2Faith
 * @date 2026/12/31
 * @desc 委托调用支持工具类
 */
public class HitlDelegateCallSupport {

    /**
     * 委托调用协议工具名（单一来源：工具定义壳常量）
     */
    public static final String INVOKE_TOOL = DelegatingInvokeTools.INVOKE_TOOL;

    /**
     * 动态 system 槽位聚合的 turn extensions 键
     */
    public static final String EXT_KEY_DYNAMIC_SYSTEM_SECTIONS = "delegate.dynamicSystemSections";

    /**
     * 封包 JSON 结构键（封包结构固定为 {"arguments": <嵌套参数对象>, "toolName": "<真实工具名>"}）
     */
    public static final String KEY_ARGUMENTS = "arguments";
    public static final String KEY_TOOL_NAME = "toolName";

    /**
     * 尾消息 XML 标签
     */
    public static final String XML_TAG_RUNTIME_CONTEXT = "runtime-context";
    public static final String XML_TAG_CONTEXT_RULE = "context-rule";
    public static final String XML_TAG_TOOL_DEFINITIONS = "tool-definitions";
    public static final String XML_TAG_TOOL = "tool";
    public static final String XML_TAG_SYSTEM_REMINDERS = "system-reminders";
    public static final String XML_TAG_SYSTEM = "system";
    public static final String XML_TAG_PARAMETERS = "parameters";
    public static final String XML_ATTR_NAME = "name";
    public static final String XML_ATTR_DESCRIPTION = "description";

    /**
     * 尾消息根节点的固定指令文本
     */
    public static final String INVOKE_TOOL_INSTRUCTION =
            "To call a tool listed in tool-definitions, call the fixed tool `invoke_tool` "
                    + "with parameter toolName (tool name) and arguments (JSON object of that tool's parameters).";

    /**
     * 封包/解包规范化专用 ordered 序列化器（独立实例：JsonGenerator 克隆后置 ordered=true，
     * Map 键按字典序输出，保证跨轮、跨会话缓存前缀字节稳定；不复用环境中的 jsonSerializer）
     */
    public static final Json2Serializer ORDERED_JSON_SERIALIZER = createOrderedJsonSerializer();

    /**
     * 提示词片段两级比较器：槽位类型（STABLE 前 / DYNAMIC 后）→ 标准槽位声明序 →
     * 自定义槽位排标准之后按 getSlot 字典序 → 同槽位 order
     */
    public static final Comparator<PromptSection> PROMPT_SECTION_COMPARATOR = new Comparator<PromptSection>() {
        @Override
        public int compare(PromptSection o1, PromptSection o2) {
            PromptSlot s1 = o1 == null ? null : o1.getSlot();
            PromptSlot s2 = o2 == null ? null : o2.getSlot();
            // 一级：槽位类型声明顺序（STABLE 前、DYNAMIC 后）
            int cmp = Integer.compare(slotTypeOrdinal(s1), slotTypeOrdinal(s2));
            if (cmp != 0) {
                return cmp;
            }
            // 二级：标准槽位声明序；自定义槽位（ordinalOf=-1 映射 MAX_VALUE）排在标准之后
            cmp = Integer.compare(slotOrdinal(s1), slotOrdinal(s2));
            if (cmp != 0) {
                return cmp;
            }
            // 三级：自定义槽位按 getSlot 字典序（null 兜底），标准槽位同枚举名相等 → 0 保持注册顺序
            cmp = compareSlotName(s1, s2);
            if (cmp != 0) {
                return cmp;
            }
            // 四级：同槽位内 order
            return Integer.compare(o1 == null ? 0 : o1.getOrder(), o2 == null ? 0 : o2.getOrder());
        }
    };

    // ///////////////////////////////////////////////
    // 固定工具判定

    /**
     * 判断是否为固定工具（满足任一条件）：
     * 1. 框架保护工具（HitlContextInjector.isFixedTool 基础判定，单向依赖）；
     * 2. 工具名为 invoke_tool（且 enableDelegateCall=true）；
     * 3. delegateFixedToolNames 中配置的工具名（仅在 enableDelegateCall=true 时生效）。
     * 会话结构化结果临时工具不纳入本判定（其签名为 (tool, ctx)，无 session 参数），
     * 由 rewriteToolsAndAppendTail 的 tools 重写步骤单独纳入固定集。
     */
    public static boolean isFixedTool(ToolDefinition tool, HitlAgentContext ctx) {
        if (HitlContextInjector.isFixedTool(tool, ctx)) {
            return true;
        }
        if (tool == null || tool.getName() == null || ctx == null || !ctx.isEnableDelegateCall()) {
            return false;
        }
        String name = tool.getName();
        if (INVOKE_TOOL.equals(name)) {
            return true;
        }
        List<String> names = ctx.getDelegateFixedToolNames();
        if (names != null && !names.isEmpty()) {
            for (String item : names) {
                if (item != null && item.equals(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    // ///////////////////////////////////////////////
    // 槽位类型辅助

    /**
     * 判断槽位是否为动态槽位（DYNAMIC 尾部聚合）
     * slot 为 null 或 getSlotType() 为 null 兜底按 DYNAMIC 处理（与排序兜底一致）
     */
    public static boolean isDynamicSlot(PromptSlot slot) {
        PromptSlotType type = slot == null ? null : slot.getSlotType();
        return type == null || type == PromptSlotType.DYNAMIC;
    }

    /**
     * 收集动态槽位内容到 turn extensions（键 EXT_KEY_DYNAMIC_SYSTEM_SECTIONS），
     * 由 rewrite 阶段合并进尾消息 system-reminders（回显事件由调用方照常发射）
     */
    public static void collectDynamicSystemSection(HitlTurnContext turn, PromptSection section) {
        if (turn == null || section == null || section.getContent() == null || section.getContent().trim().isEmpty()) {
            return;
        }
        // 直接操作 extension 中保存的列表对象（collectDynamicSystemSections 返回防御性副本，不可用于追加）
        Object obj = turn.getExtension(EXT_KEY_DYNAMIC_SYSTEM_SECTIONS);
        List<String> list;
        if (obj instanceof List) {
            list = (List<String>) obj;
        } else {
            list = new ArrayList<>();
            turn.extension(EXT_KEY_DYNAMIC_SYSTEM_SECTIONS, list);
        }
        list.add(section.getContent());
    }

    /**
     * 获取已收集的动态槽位内容列表（无收集返回 null）
     */
    public static List<String> collectDynamicSystemSections(HitlTurnContext turn) {
        if (turn == null) {
            return null;
        }
        Object obj = turn.getExtension(EXT_KEY_DYNAMIC_SYSTEM_SECTIONS);
        if (obj instanceof List) {
            return new ArrayList<>((List<String>) obj);
        }
        return null;
    }

    // ///////////////////////////////////////////////
    // 解包（模型结果写历史前，唯一解包点）

    /**
     * 尝试解包模型结果中的 invoke_tool 调用为真实工具调用（绝对透明）
     * <p>
     * 仅对名称为 invoke_tool 的调用尝试解析，其余调用一律原样保留；
     * 解析或校验失败原样保留 invoke_tool 调用（丢给后续审批/执行流程，失败语义由 InvokeToolDelegateHandler 收口）；
     * 校验通过时构造真实 ToolCallRequest（id 沿用、name=真实工具、arguments=ordered 规范化 JSON）。
     * 返回原 resp（无任何 invoke_tool 调用被解包时原对象返回，否则设置新列表后返回）。
     */
    public static AssistantMessage unwrapAssistant(HitlAgentSession session, HitlTurnContext turn, AssistantMessage resp) {
        if (resp == null) {
            return resp;
        }
        List<ToolCallRequest> calls = resp.getToolCallRequestList();
        if (calls == null || calls.isEmpty()) {
            return resp;
        }
        ToolManager toolManager = resolveToolManager(session, turn);
        if (toolManager == null) {
            return resp;
        }
        List<ToolCallRequest> unwrapped = new ArrayList<>(calls.size());
        boolean changed = false;
        for (ToolCallRequest call : calls) {
            ToolCallRequest real = tryUnwrapCall(toolManager, call);
            if (real == null) {
                // 非 invoke_tool 调用或解析/校验失败：原样保留
                unwrapped.add(call);
                continue;
            }
            unwrapped.add(real);
            changed = true;
        }
        if (!changed) {
            return resp;
        }
        resp.setToolCallRequestList(unwrapped);
        return resp;
    }

    /**
     * 尝试解包单条调用：非 invoke_tool 调用或解析/校验失败返回 null（原样保留），
     * 成功返回构造好的真实 ToolCallRequest（id 沿用）
     */
    protected static ToolCallRequest tryUnwrapCall(ToolManager toolManager, ToolCallRequest call) {
        if (call == null || !INVOKE_TOOL.equals(call.getName())) {
            return null;
        }
        // 1. 解析 invoke_tool 的 arguments，提取 toolName 与嵌套参数
        String toolName;
        Object arguments;
        try {
            Object parsed = ORDERED_JSON_SERIALIZER.deserialize(call.getArguments());
            if (!(parsed instanceof Map)) {
                return null;
            }
            Map<?, ?> map = (Map<?, ?>) parsed;
            Object nameObj = map.get(KEY_TOOL_NAME);
            if (nameObj == null) {
                return null;
            }
            toolName = String.valueOf(nameObj);
            arguments = map.get(KEY_ARGUMENTS);
        } catch (Throwable e) {
            return null;
        }
        // 2/3. 复用统一验证规则（拒绝空名/自递归/未注册工具 + schema 校验，失败抛 ValidateException）
        ToolBaseCallRequest request;
        try {
            request = InvokeToolDelegateHandler.parseAndValidate(toolManager, ORDERED_JSON_SERIALIZER, toolName, arguments);
        } catch (Throwable e) {
            return null;
        }
        // 4. 构造真实 ToolCallRequest：id 沿用、name=真实工具、arguments=ordered 规范化 JSON
        ToolCallRequest real = new ToolCallRequest();
        real.setId(call.getId());
        real.setName(request.getName());
        real.setArguments(request.getArguments());
        return real;
    }

    // ///////////////////////////////////////////////
    // 封包与 tools 重写 + 动态尾消息（发送模型前，唯一封包点）

    /**
     * 封包 assistant tool_calls + tools 固定集重写排序 + 追加动态尾消息
     * <p>
     * 只作用于 modelReq 发送视图，历史对象不动（封包基于 AssistantMessage.copy() 副本替换列表项）；
     * 本轮工具列表中不存在 invoke_tool 定义时整体跳过（退化安全，保持原行为）；
     * 动态工具与动态 system 均为空时只跳过尾消息追加，封包与 tools 重写仍然执行。
     */
    public static void rewriteToolsAndAppendTail(HitlAgentSession session, HitlTurnContext turn, AiRequest modelReq) {
        if (modelReq == null) {
            return;
        }
        List<ToolDefinition> sourceTools = modelReq.getToolList();
        // 退化安全：invoke_tool 缺失时整体跳过
        if (findTool(sourceTools, INVOKE_TOOL) == null) {
            return;
        }
        HitlAgentContext ctx = session == null ? null : session.getContext();
        HitlRuntimeContext runtime = resolveRuntime(session, turn);

        // 固定工具名集合（含会话结构化结果工具，不含 invoke_tool 之外的配置名见 isFixedTool）
        Set<String> fixedNames = collectFixedToolNames(sourceTools, ctx, session);

        // 1. 封包 assistant tool_calls（copy 后替换，严禁就地修改共享历史对象）
        rewriteAssistantToolCalls(modelReq, runtime, fixedNames);

        // 2. tools 重写：固定工具集合（含 invoke_tool 与结构化结果工具），按 name 字典序去重
        List<ToolDefinition> fixedTools = collectFixedTools(sourceTools, fixedNames, session);
        modelReq.setToolList(new CopyOnWriteArrayList<>(fixedTools));

        // 3. 动态工具（重写前 toolList 剔除固定后的剩余工具，按名排序去重；
        //    再过滤与最终 tools 列表尾段同名（忽略 provider 前缀）的工具，避免重复暴露浪费输入 token）
        List<ToolDefinition> dynamicTools =
                filterDuplicateExposedTools(collectDynamicTools(sourceTools, fixedNames), fixedTools);

        // 4. 动态尾消息（动态工具 schema + dynamic system sections；两者均空时跳过）
        List<String> dynamicSections = collectDynamicSystemSections(turn);
        if (!dynamicTools.isEmpty() || (dynamicSections != null && !dynamicSections.isEmpty())) {
            modelReq.getMessageList().add(new UserMessage(buildTailMessage(runtime, dynamicTools, dynamicSections)));
        }
    }

    /**
     * 封包条件（满足全部才封包，否则原样保留）：
     * 1. 调用名为非固定工具（不在本轮固定工具名集合）；
     * 2. ToolManager 中存在该工具定义（幻觉工具名原样保留，执行时自然报错）。
     */
    protected static void rewriteAssistantToolCalls(AiRequest modelReq, HitlRuntimeContext runtime, Set<String> fixedNames) {
        List<AiMessage> messages = modelReq.getMessageList();
        if (messages == null) {
            return;
        }
        ToolManager toolManager = runtime == null ? null : runtime.toolManager();
        for (int i = 0; i < messages.size(); i++) {
            AiMessage msg = messages.get(i);
            if (!(msg instanceof AssistantMessage)) {
                // ToolMessage 不封包：模型协议发送 tool 消息只取 id + text，echo 载荷保持真实工具形态
                continue;
            }
            AssistantMessage assistant = (AssistantMessage) msg;
            List<ToolCallRequest> calls = assistant.getToolCallRequestList();
            if (calls == null || calls.isEmpty()) {
                continue;
            }
            List<ToolCallRequest> wrapped = new ArrayList<>(calls.size());
            boolean changed = false;
            for (ToolCallRequest call : calls) {
                ToolCallRequest replace = wrapCall(toolManager, fixedNames, call);
                if (replace == null) {
                    wrapped.add(call);
                    continue;
                }
                wrapped.add(replace);
                changed = true;
            }
            if (!changed) {
                continue;
            }
            // 共享引用约束：基于 copy() 副本操作并替换列表项，历史对象不动
            AssistantMessage copy = assistant.copy();
            copy.setToolCallRequestList(wrapped);
            messages.set(i, copy);
        }
    }

    /**
     * 封包单条调用：满足封包条件时生成 invoke_tool 封包调用（id 沿用），否则返回 null（原样保留）
     */
    protected static ToolCallRequest wrapCall(ToolManager toolManager, Set<String> fixedNames, ToolCallRequest call) {
        if (call == null || call.getName() == null) {
            return null;
        }
        String name = call.getName();
        if (fixedNames.contains(name)) {
            // 固定工具直接调用原样保留
            return null;
        }
        if (!existsTool(toolManager, name)) {
            // 幻觉工具名原样保留
            return null;
        }
        Object nested;
        if (call.getArguments() == null || call.getArguments().trim().isEmpty()) {
            nested = Collections.emptyMap();
        } else {
            try {
                nested = ORDERED_JSON_SERIALIZER.deserialize(call.getArguments());
            } catch (Throwable e) {
                // 无法解析的参数原样保留
                return null;
            }
        }
        // 封包 JSON 结构固定为 {"arguments": <嵌套参数对象>, "toolName": "<真实工具名>"}（ordered 键序稳定）
        Map<String, Object> packet = new LinkedHashMap<>();
        packet.put(KEY_ARGUMENTS, nested);
        packet.put(KEY_TOOL_NAME, name);
        ToolCallRequest wrapped = new ToolCallRequest();
        wrapped.setId(call.getId());
        wrapped.setName(INVOKE_TOOL);
        wrapped.setArguments(ORDERED_JSON_SERIALIZER.serialize(packet));
        return wrapped;
    }

    // ///////////////////////////////////////////////
    // tools 集合与尾消息构建

    /**
     * 收集固定工具名集合（isFixedTool 判定 + 会话结构化结果工具）
     */
    protected static Set<String> collectFixedToolNames(List<ToolDefinition> sourceTools, HitlAgentContext ctx, HitlAgentSession session) {
        Set<String> names = new TreeSet<>();
        if (sourceTools != null) {
            for (ToolDefinition tool : sourceTools) {
                if (tool == null || tool.getName() == null) {
                    continue;
                }
                if (isFixedTool(tool, ctx)) {
                    names.add(tool.getName());
                }
            }
        }
        ToolDefinition structure = session == null ? null : session.getStructureResultTool();
        if (structure != null && structure.getName() != null) {
            names.add(structure.getName());
        }
        return names;
    }

    /**
     * 收集重写后的固定工具集合（源列表中满足固定名的工具 + 结构化结果工具兜底），按 name 字典序去重
     */
    protected static List<ToolDefinition> collectFixedTools(List<ToolDefinition> sourceTools, Set<String> fixedNames, HitlAgentSession session) {
        Map<String, ToolDefinition> fixedMap = new LinkedHashMap<>();
        if (sourceTools != null) {
            for (ToolDefinition tool : sourceTools) {
                if (tool == null || tool.getName() == null) {
                    continue;
                }
                if (fixedNames.contains(tool.getName()) && !fixedMap.containsKey(tool.getName())) {
                    fixedMap.put(tool.getName(), tool);
                }
            }
        }
        // 结构化结果工具兜底（即使不在本轮 toolList 也纳入固定集）
        ToolDefinition structure = session == null ? null : session.getStructureResultTool();
        if (structure != null && structure.getName() != null && !fixedMap.containsKey(structure.getName())) {
            fixedMap.put(structure.getName(), structure);
        }
        List<ToolDefinition> ret = new ArrayList<>(fixedMap.values());
        Collections.sort(ret, TOOL_NAME_COMPARATOR);
        return ret;
    }

    /**
     * 收集动态工具（重写前 toolList 剔除固定工具后的剩余工具），按 name 字典序去重
     */
    protected static List<ToolDefinition> collectDynamicTools(List<ToolDefinition> sourceTools, Set<String> fixedNames) {
        Map<String, ToolDefinition> dynamicMap = new LinkedHashMap<>();
        if (sourceTools != null) {
            for (ToolDefinition tool : sourceTools) {
                if (tool == null || tool.getName() == null) {
                    continue;
                }
                if (fixedNames.contains(tool.getName())) {
                    continue;
                }
                if (!dynamicMap.containsKey(tool.getName())) {
                    dynamicMap.put(tool.getName(), tool);
                }
            }
        }
        List<ToolDefinition> ret = new ArrayList<>(dynamicMap.values());
        Collections.sort(ret, TOOL_NAME_COMPARATOR);
        return ret;
    }

    /**
     * 过滤重复暴露的动态工具：与最终 tools 列表（固定工具集）短名（尾段，忽略 provider 前缀）
     * 相同的工具已原生暴露给模型 API，不再注入尾部 tool-definitions 重复暴露（避免浪费输入 token）。
     * <p>
     * 典型场景：delegate 侧注册的 {@code app_context.invoke_tool}（provider 前缀）与基座固定暴露的
     * {@code invoke_tool} 是同一工具，后者已在 tools 中，前者不应再进入尾消息。
     */
    protected static List<ToolDefinition> filterDuplicateExposedTools(List<ToolDefinition> dynamicTools,
                                                                      List<ToolDefinition> fixedTools) {
        if (dynamicTools == null || dynamicTools.isEmpty()) {
            return dynamicTools;
        }
        Set<String> exposedNames = new TreeSet<>();
        if (fixedTools != null) {
            for (ToolDefinition tool : fixedTools) {
                if (tool != null && tool.getName() != null) {
                    exposedNames.add(toolShortName(tool.getName()));
                }
            }
        }
        if (exposedNames.isEmpty()) {
            return dynamicTools;
        }
        List<ToolDefinition> ret = new ArrayList<>(dynamicTools.size());
        for (ToolDefinition tool : dynamicTools) {
            if (tool != null && tool.getName() != null && exposedNames.contains(toolShortName(tool.getName()))) {
                continue;
            }
            ret.add(tool);
        }
        return ret;
    }

    /**
     * 工具短名（取 name 最后一段，剥离 provider 前缀；无分隔符原样返回，null 兜底空串）
     */
    protected static String toolShortName(String name) {
        if (name == null) {
            return "";
        }
        int idx = name.lastIndexOf('.');
        return idx < 0 ? name : name.substring(idx + 1);
    }

    /**
     * 构建动态尾消息 XML（root: runtime-context → tool-definitions/tool + system-reminders/system）
     */
    protected static String buildTailMessage(HitlRuntimeContext runtime, List<ToolDefinition> dynamicTools, List<String> dynamicSections) {
        IJsonSerializer json = runtime == null ? null : runtime.jsonSerializer();
        if (json == null) {
            json = new Json2Serializer();
        }
        StringBuilder builder = new StringBuilder();
        builder.append("<").append(XML_TAG_RUNTIME_CONTEXT).append(">\n");
        builder.append("  <").append(XML_TAG_CONTEXT_RULE).append(">\n")
                .append("    ").append(XmlUtil.escapeXml(INVOKE_TOOL_INSTRUCTION)).append("\n")
                .append("  </").append(XML_TAG_CONTEXT_RULE).append(">\n");
        if (dynamicTools != null && !dynamicTools.isEmpty()) {
            builder.append("<").append(XML_TAG_TOOL_DEFINITIONS).append(">\n");
            for (ToolDefinition tool : dynamicTools) {
                appendToolElement(builder, tool, json);
            }
            builder.append("</").append(XML_TAG_TOOL_DEFINITIONS).append(">\n");
        }
        if (dynamicSections != null && !dynamicSections.isEmpty()) {
            builder.append("<").append(XML_TAG_SYSTEM_REMINDERS).append(">\n");
            for (String content : dynamicSections) {
                builder.append("  <").append(XML_TAG_SYSTEM).append(">")
                        .append(XmlUtil.escapeXml(content))
                        .append("</").append(XML_TAG_SYSTEM).append(">\n");
            }
            builder.append("</").append(XML_TAG_SYSTEM_REMINDERS).append(">\n");
        }
        builder.append("</").append(XML_TAG_RUNTIME_CONTEXT).append(">");
        return builder.toString();
    }

    /**
     * 追加单个动态工具元素（name/description 属性转义 + parameters 子元素经 runtime.jsonSerializer 序列化）
     */
    protected static void appendToolElement(StringBuilder builder, ToolDefinition tool, IJsonSerializer json) {
        builder.append("  <").append(XML_TAG_TOOL)
                .append(" ").append(XML_ATTR_NAME).append("=\"").append(XmlUtil.escapeXmlComponent(tool.getName())).append("\"")
                .append(" ").append(XML_ATTR_DESCRIPTION).append("=\"").append(XmlUtil.escapeXmlComponent(tool.getDescription())).append("\"")
                .append(">\n");
        String parameters = null;
        if (tool.getJsonSchema() != null && tool.getJsonSchema().getParameters() != null) {
            try {
                parameters = json.serialize(tool.getJsonSchema().getParameters());
            } catch (Throwable e) {
                parameters = null;
            }
        }
        if (parameters == null) {
            parameters = "{}";
        }
        builder.append("    <").append(XML_TAG_PARAMETERS).append(">")
                .append(XmlUtil.escapeXml(parameters))
                .append("</").append(XML_TAG_PARAMETERS).append(">\n");
        builder.append("  </").append(XML_TAG_TOOL).append(">\n");
    }

    // ///////////////////////////////////////////////
    // 运行期依赖解析与工具查找

    /**
     * 解析运行期上下文：优先 turn.runtime，缺省回退 session.runtimeContext
     */
    protected static HitlRuntimeContext resolveRuntime(HitlAgentSession session, HitlTurnContext turn) {
        if (turn != null && turn.getRuntime() != null) {
            return turn.getRuntime();
        }
        if (session != null) {
            return session.getRuntimeContext();
        }
        return null;
    }

    /**
     * 解析工具管理器（运行期上下文缺失返回 null）
     */
    protected static ToolManager resolveToolManager(HitlAgentSession session, HitlTurnContext turn) {
        HitlRuntimeContext runtime = resolveRuntime(session, turn);
        return runtime == null ? null : runtime.toolManager();
    }

    /**
     * 按名查找工具定义（列表缺失/未命中返回 null）
     */
    protected static ToolDefinition findTool(List<ToolDefinition> tools, String name) {
        if (tools == null || name == null) {
            return null;
        }
        for (ToolDefinition tool : tools) {
            if (tool != null && name.equals(tool.getName())) {
                return tool;
            }
        }
        return null;
    }

    /**
     * 判断工具管理器全集（listTools）中是否存在指定工具名
     */
    protected static boolean existsTool(ToolManager toolManager, String name) {
        if (toolManager == null || name == null) {
            return false;
        }
        List<ToolDefinition> list = toolManager.listTools();
        if (list == null) {
            return false;
        }
        for (ToolDefinition tool : list) {
            if (tool != null && name.equals(tool.getName())) {
                return true;
            }
        }
        return false;
    }

    // ///////////////////////////////////////////////
    // 内部工具

    /**
     * 槽位类型声明序号（null 兜底 DYNAMIC）
     */
    protected static int slotTypeOrdinal(PromptSlot slot) {
        PromptSlotType type = slot == null ? null : slot.getSlotType();
        if (type == null) {
            return PromptSlotType.DYNAMIC.ordinal();
        }
        return type.ordinal();
    }

    /**
     * 标准槽位声明序号（自定义槽位映射 MAX_VALUE，排在标准槽位之后）
     */
    protected static int slotOrdinal(PromptSlot slot) {
        int ord = StdPromptSlot.ordinalOf(slot);
        return ord < 0 ? Integer.MAX_VALUE : ord;
    }

    /**
     * 槽位标识字典序（null 兜底空串）
     */
    protected static int compareSlotName(PromptSlot s1, PromptSlot s2) {
        String n1 = s1 == null ? "" : s1.getSlot();
        String n2 = s2 == null ? "" : s2.getSlot();
        n1 = n1 == null ? "" : n1;
        n2 = n2 == null ? "" : n2;
        return n1.compareTo(n2);
    }

    /**
     * 工具名比较器（null 名兜底空串，保持稳定）
     */
    protected static final Comparator<ToolDefinition> TOOL_NAME_COMPARATOR = new Comparator<ToolDefinition>() {
        @Override
        public int compare(ToolDefinition o1, ToolDefinition o2) {
            String n1 = o1 == null || o1.getName() == null ? "" : o1.getName();
            String n2 = o2 == null || o2.getName() == null ? "" : o2.getName();
            return n1.compareTo(n2);
        }
    };

    /**
     * 创建封包/解包规范化专用 ordered 序列化器（独立实例，与任何环境 serializer 无关）
     */
    protected static Json2Serializer createOrderedJsonSerializer() {
        JsonGenerator generator = JsonGenerator.INSTANCE.clone();
        generator.setOrdered(true);
        return new Json2Serializer(generator);
    }
}
