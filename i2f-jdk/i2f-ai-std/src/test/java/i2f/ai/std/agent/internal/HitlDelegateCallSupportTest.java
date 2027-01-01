package i2f.ai.std.agent.internal;

import i2f.ai.std.agent.HitlAgentContext;
import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.agent.HitlMessage;
import i2f.ai.std.agent.event.HitlAgentEventType;
import i2f.ai.std.agent.plugin.HitlPluginRegistry;
import i2f.ai.std.agent.plugin.HitlTurnContext;
import i2f.ai.std.agent.plugin.prompt.PromptSection;
import i2f.ai.std.agent.plugin.prompt.PromptSlot;
import i2f.ai.std.agent.plugin.prompt.PromptSlotType;
import i2f.ai.std.agent.plugin.prompt.StdPromptSlot;
import i2f.ai.std.agent.runtime.HitlRuntimeContext;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.rag.RagEmbeddingCache;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.schema.JsonSchema;
import i2f.ai.std.tool.schema.data.FunctionJsonSchema;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;

/**
 * HitlDelegateCallSupport 单元测试（plain main 风格，无网络依赖）
 * <p>
 * 覆盖：
 * isFixedTool（框架保护 / invoke_tool / 配置固定工具仅开关开启生效 / structureResultTool 不参与）；
 * isDynamicSlot 与 collectDynamicSystemSection；StdPromptSlot 6 槽位与两级排序比较器（含自定义槽位）；
 * unwrapAssistant（合法解包 id 沿用、非 invoke_tool/未知工具/自递归/非法 JSON/schema 失败原样保留）；
 * rewriteToolsAndAppendTail（封包、固定与幻觉原样、ToolMessage 不封包、历史不被修改、
 * tools 固定集字典序重写、尾消息 XML 转义、无动态内容跳过尾消息、invoke_tool 缺失整体跳过、封包字节稳定、
 * 尾消息过滤与 tools 重复暴露的工具（尾段同名，忽略 provider 前缀））。
 *
 * @author Ice2Faith
 * @date 2026/12/31
 * @desc 委托调用支持工具类单元测试
 */
public class HitlDelegateCallSupportTest {

    private static int passed = 0;

    public static void main(String[] args) throws Throwable {
        testIsFixedTool();
        testIsDynamicSlot();
        testCollectDynamicSystemSection();
        testPromptSlotTypes();
        testPromptSectionComparator();
        testUnwrapLegal();
        testUnwrapNotInvokeKept();
        testUnwrapUnknownToolKept();
        testUnwrapSelfRecursionKept();
        testUnwrapInvalidJsonKept();
        testUnwrapSchemaFailKept();
        testRewritePackAndToolsAndTail();
        testRewriteFilterDuplicateExposedTools();
        testRewriteKeepFixedAndHallucination();
        testRewriteToolMessageNotPacked();
        testRewriteNoDynamicTail();
        testRewriteInvokeMissingSkip();
        testWrapCallBytesStable();
        System.out.println("all passed: " + passed);
    }

    // ///////////////////////////////////////////////
    // 假实现

    /**
     * 测试工具定义（名称/描述/参数 schema 可定制）
     */
    public static class FakeTool implements ToolDefinition {
        private final String name;
        private final String description;
        private final Map<String, Object> parameters;

        FakeTool(String name, Map<String, Object> parameters) {
            this(name, "fake tool " + name, parameters);
        }

        FakeTool(String name, String description, Map<String, Object> parameters) {
            this.name = name;
            this.description = description;
            this.parameters = parameters;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getDescription() {
            return description;
        }

        @Override
        public FunctionJsonSchema getJsonSchema() {
            FunctionJsonSchema schema = new FunctionJsonSchema();
            schema.setName(name);
            schema.setDescription(description);
            schema.setStrict(true);
            schema.setParameters(parameters);
            return schema;
        }

        @Override
        public Set<String> getTags() {
            return Collections.emptySet();
        }
    }

    /**
     * 测试工具管理器（listTools 全集 + callTool 桩）
     */
    public static class FakeToolManager implements ToolManager {
        private final List<ToolDefinition> tools = new ArrayList<>();

        FakeToolManager(ToolDefinition... tools) {
            Collections.addAll(this.tools, tools);
        }

        @Override
        public List<ToolDefinition> listTools() {
            return tools;
        }

        @Override
        public boolean support(ToolBaseCallRequest request) {
            return true;
        }

        @Override
        public Object callTool(ToolBaseCallRequest request) throws Throwable {
            return "result:" + request.getName();
        }
    }

    /**
     * 测试运行期上下文（仅工具管理器与 JSON 序列化器可用）
     */
    public static class FakeRuntime implements HitlRuntimeContext {
        public ToolManager toolManager;
        public IJsonSerializer jsonSerializer = new Json2Serializer();

        @Override
        public AiModel model() {
            return null;
        }

        @Override
        public ToolManager toolManager() {
            return toolManager;
        }

        @Override
        public RagWorker ragWorker() {
            return null;
        }

        @Override
        public SkillsTools skillsTools() {
            return null;
        }

        @Override
        public IJsonSerializer jsonSerializer() {
            return jsonSerializer;
        }

        @Override
        public ExecutorService toolPool() {
            return null;
        }

        @Override
        public RagEmbeddingCache embeddingCache() {
            return null;
        }

        @Override
        public HitlPluginRegistry plugins() {
            return HitlPluginRegistry.empty();
        }
    }

    /**
     * 自定义槽位（非标准槽位，验证排序与分流兜底）
     */
    public static class CustomSlot implements PromptSlot {
        @Override
        public PromptSlotType getSlotType() {
            return PromptSlotType.DYNAMIC;
        }

        @Override
        public String getSlot() {
            return "custom-zzz";
        }
    }

    // ///////////////////////////////////////////////
    // 助手

    private static Map<String, Object> schema(String type) {
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put(JsonSchema.SchemaField.TYPE, type);
        return ret;
    }

    private static Map<String, Object> objSchema(Map<String, Object> properties, String... required) {
        Map<String, Object> ret = schema(JsonSchema.SchemaType.OBJECT);
        if (properties != null) {
            ret.put(JsonSchema.SchemaField.PROPERTIES, properties);
        }
        if (required != null && required.length > 0) {
            ret.put(JsonSchema.SchemaField.REQUIRED, Arrays.asList(required));
        }
        return ret;
    }

    private static ToolDefinition fakeTool(String name, Map<String, Object> parameters) {
        return new FakeTool(name, parameters);
    }

    private static HitlAgentSession buildSession(HitlAgentContext ctx) {
        HitlAgentSession session = new HitlAgentSession();
        session.setContext(ctx);
        session.setMessageList(new CopyOnWriteArrayList<>());
        return session;
    }

    private static HitlTurnContext buildTurn(HitlAgentSession session, HitlRuntimeContext runtime) {
        HitlTurnContext turn = new HitlTurnContext();
        turn.setSession(session);
        turn.setAgentContext(session.getContext());
        turn.setRuntime(runtime);
        return turn;
    }

    private static FakeRuntime buildRuntime(FakeToolManager manager) {
        FakeRuntime runtime = new FakeRuntime();
        runtime.toolManager = manager;
        return runtime;
    }

    private static ToolCallRequest buildCall(String id, String name, String arguments) {
        ToolCallRequest call = new ToolCallRequest();
        call.setId(id);
        call.setName(name);
        call.setArguments(arguments);
        return call;
    }

    /**
     * 构造 invoke_tool 封包调用（封包 JSON 用 ordered 序列化器保证键序）
     */
    private static ToolCallRequest buildInvokeCall(String id, String toolName, Object nestedArguments) {
        Map<String, Object> packet = new LinkedHashMap<>();
        packet.put(HitlDelegateCallSupport.KEY_ARGUMENTS, nestedArguments);
        packet.put(HitlDelegateCallSupport.KEY_TOOL_NAME, toolName);
        return buildCall(id, HitlDelegateCallSupport.INVOKE_TOOL,
                HitlDelegateCallSupport.ORDERED_JSON_SERIALIZER.serialize(packet));
    }

    private static void pass() {
        passed++;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("ASSERT FAIL: " + message);
        }
    }

    private static void eq(Object expected, Object actual, String message) {
        if (expected == null) {
            if (actual != null) {
                throw new AssertionError("ASSERT FAIL: " + message + ", expected=<null>, actual=" + actual);
            }
            return;
        }
        if (!expected.equals(actual)) {
            throw new AssertionError("ASSERT FAIL: " + message + ", expected=" + expected + ", actual=" + actual);
        }
    }

    // ///////////////////////////////////////////////
    // 用例

    private static void testIsFixedTool() {
        HitlAgentContext ctx = new HitlAgentContext(); // enableDelegateCall 默认 true
        check(HitlDelegateCallSupport.isFixedTool(fakeTool("search_tools", null), ctx), "framework protected fixed");
        check(HitlDelegateCallSupport.isFixedTool(fakeTool("invoke_tool", null), ctx), "invoke_tool fixed when enabled");
        ctx.setDelegateFixedToolNames(Arrays.asList("calc"));
        check(HitlDelegateCallSupport.isFixedTool(fakeTool("calc", null), ctx), "configured fixed tool");
        check(!HitlDelegateCallSupport.isFixedTool(fakeTool("echo", null), ctx), "dynamic tool not fixed");
        check(!HitlDelegateCallSupport.isFixedTool(null, ctx), "null tool not fixed");
        check(!HitlDelegateCallSupport.isFixedTool(fakeTool("invoke_tool", null), null), "null ctx not fixed");

        ctx.setEnableDelegateCall(false);
        check(HitlDelegateCallSupport.isFixedTool(fakeTool("search_tools", null), ctx), "framework fixed unaffected by switch");
        check(!HitlDelegateCallSupport.isFixedTool(fakeTool("invoke_tool", null), ctx), "invoke_tool not fixed when disabled");
        check(!HitlDelegateCallSupport.isFixedTool(fakeTool("calc", null), ctx), "configured tool ignored when disabled");

        // structureResultTool 不参与 isFixedTool（由 rewrite 的 tools 重写步骤单独纳入固定集）
        check(!HitlDelegateCallSupport.isFixedTool(fakeTool("result_store_uuid", null), ctx), "structure tool not in isFixedTool");
        pass();
    }

    private static void testIsDynamicSlot() {
        check(!HitlDelegateCallSupport.isDynamicSlot(StdPromptSlot.STABLE_SYSTEM), "stable system not dynamic");
        check(!HitlDelegateCallSupport.isDynamicSlot(StdPromptSlot.TOOL_DYNAMIC), "tool dynamic is stable");
        check(HitlDelegateCallSupport.isDynamicSlot(StdPromptSlot.SKILL_LIST), "skill list dynamic");
        check(HitlDelegateCallSupport.isDynamicSlot(StdPromptSlot.SKILL_RECOMMEND), "skill recommend dynamic");
        check(HitlDelegateCallSupport.isDynamicSlot(StdPromptSlot.RAG_POSITIVE), "rag positive dynamic");
        check(HitlDelegateCallSupport.isDynamicSlot(StdPromptSlot.DYNAMIC_TURN), "dynamic turn dynamic");
        check(HitlDelegateCallSupport.isDynamicSlot(null), "null slot fallback dynamic");
        check(HitlDelegateCallSupport.isDynamicSlot(new PromptSlot() {
            @Override
            public PromptSlotType getSlotType() {
                return null;
            }

            @Override
            public String getSlot() {
                return "custom-null-type";
            }
        }), "null type fallback dynamic");
        check(HitlDelegateCallSupport.isDynamicSlot(new CustomSlot()), "custom dynamic slot");
        pass();
    }

    private static void testCollectDynamicSystemSection() {
        HitlTurnContext turn = new HitlTurnContext();
        HitlDelegateCallSupport.collectDynamicSystemSection(turn, PromptSection.of(StdPromptSlot.SKILL_LIST, "section-a"));
        HitlDelegateCallSupport.collectDynamicSystemSection(turn, PromptSection.of(StdPromptSlot.DYNAMIC_TURN, "section-b"));
        HitlDelegateCallSupport.collectDynamicSystemSection(turn, PromptSection.of(StdPromptSlot.DYNAMIC_TURN, "   "));
        HitlDelegateCallSupport.collectDynamicSystemSection(turn, null);
        List<String> sections = HitlDelegateCallSupport.collectDynamicSystemSections(turn);
        eq(2, sections.size(), "collected sections count");
        eq("section-a", sections.get(0), "first section content");
        eq("section-b", sections.get(1), "second section content");
        check(HitlDelegateCallSupport.collectDynamicSystemSections(null) == null, "null turn no sections");
        pass();
    }

    private static void testPromptSlotTypes() {
        eq(PromptSlotType.STABLE, StdPromptSlot.STABLE_SYSTEM.getSlotType(), "stable system type");
        eq(PromptSlotType.STABLE, StdPromptSlot.TOOL_DYNAMIC.getSlotType(), "tool dynamic type");
        eq(PromptSlotType.DYNAMIC, StdPromptSlot.SKILL_LIST.getSlotType(), "skill list type");
        eq(PromptSlotType.DYNAMIC, StdPromptSlot.SKILL_RECOMMEND.getSlotType(), "skill recommend type");
        eq(PromptSlotType.DYNAMIC, StdPromptSlot.RAG_POSITIVE.getSlotType(), "rag positive type");
        eq(PromptSlotType.DYNAMIC, StdPromptSlot.DYNAMIC_TURN.getSlotType(), "dynamic turn type");
        eq("STABLE_SYSTEM", StdPromptSlot.STABLE_SYSTEM.getSlot(), "slot id is enum name");
        eq(0, StdPromptSlot.ordinalOf(StdPromptSlot.STABLE_SYSTEM), "ordinal of std slot");
        eq(5, StdPromptSlot.ordinalOf(StdPromptSlot.DYNAMIC_TURN), "ordinal of last std slot");
        eq(-1, StdPromptSlot.ordinalOf(new CustomSlot()), "ordinal of custom -1");
        eq(-1, StdPromptSlot.ordinalOf(null), "ordinal of null -1");
        pass();
    }

    private static void testPromptSectionComparator() {
        List<PromptSection> list = new ArrayList<>();
        list.add(PromptSection.of(StdPromptSlot.DYNAMIC_TURN, 0, "d", HitlAgentEventType.ECHO_SYSTEM_INJECT));
        list.add(PromptSection.of(StdPromptSlot.SKILL_LIST, 0, "s", HitlAgentEventType.ECHO_SYSTEM_INJECT));
        list.add(PromptSection.of(StdPromptSlot.STABLE_SYSTEM, 0, "ss", HitlAgentEventType.ECHO_SYSTEM_INJECT));
        list.add(PromptSection.of(StdPromptSlot.TOOL_DYNAMIC, 0, "td", HitlAgentEventType.ECHO_SYSTEM_INJECT));
        list.add(PromptSection.of(new CustomSlot(), 0, "c", HitlAgentEventType.ECHO_SYSTEM_INJECT));
        Collections.sort(list, HitlDelegateCallSupport.PROMPT_SECTION_COMPARATOR);
        // 两级比较：STABLE 类型前（STABLE_SYSTEM < TOOL_DYNAMIC），DYNAMIC 类型内按声明序，
        // 自定义槽位排标准之后
        eq(StdPromptSlot.STABLE_SYSTEM, list.get(0).getSlot(), "sort 0 stable system");
        eq(StdPromptSlot.TOOL_DYNAMIC, list.get(1).getSlot(), "sort 1 tool dynamic");
        eq(StdPromptSlot.SKILL_LIST, list.get(2).getSlot(), "sort 2 skill list");
        eq(StdPromptSlot.DYNAMIC_TURN, list.get(3).getSlot(), "sort 3 dynamic turn");
        check(list.get(4).getSlot() instanceof CustomSlot, "sort 4 custom after std");

        // 同槽位内按 order 排序
        List<PromptSection> same = new ArrayList<>();
        same.add(PromptSection.of(StdPromptSlot.DYNAMIC_TURN, 3, "o3", HitlAgentEventType.ECHO_SYSTEM_INJECT));
        same.add(PromptSection.of(StdPromptSlot.DYNAMIC_TURN, 1, "o1", HitlAgentEventType.ECHO_SYSTEM_INJECT));
        same.add(PromptSection.of(StdPromptSlot.DYNAMIC_TURN, 2, "o2", HitlAgentEventType.ECHO_SYSTEM_INJECT));
        Collections.sort(same, HitlDelegateCallSupport.PROMPT_SECTION_COMPARATOR);
        eq(1, same.get(0).getOrder(), "same slot order 0");
        eq(2, same.get(1).getOrder(), "same slot order 1");
        eq(3, same.get(2).getOrder(), "same slot order 2");
        pass();
    }

    private static void testUnwrapLegal() {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(fakeTool("echo", objSchema(null, "name")));
        FakeRuntime runtime = buildRuntime(manager);

        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("name", "Tom");
        AssistantMessage resp = new AssistantMessage();
        resp.setToolCallRequestList(new ArrayList<>(Collections.singletonList(
                buildInvokeCall("call-1", "echo", nested))));

        AssistantMessage out = HitlDelegateCallSupport.unwrapAssistant(session, buildTurn(session, runtime), resp);
        List<ToolCallRequest> calls = out.getToolCallRequestList();
        eq(1, calls.size(), "unwrapped size");
        eq("call-1", calls.get(0).getId(), "id kept");
        eq("echo", calls.get(0).getName(), "name unwrapped");
        eq("{\"name\":\"Tom\"}", calls.get(0).getArguments(), "arguments ordered normalized");
        pass();
    }

    private static void testUnwrapNotInvokeKept() {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession session = buildSession(ctx);
        // 模型直接输出的具体工具：固定工具、动态工具、幻觉工具名一律原样保留（不拦截、不改写）
        FakeToolManager manager = new FakeToolManager(fakeTool("echo", null));
        FakeRuntime runtime = buildRuntime(manager);

        AssistantMessage resp = new AssistantMessage();
        resp.setToolCallRequestList(new ArrayList<>(Arrays.asList(
                buildCall("c1", "search_tools", "{}"),
                buildCall("c2", "echo", "{\"name\":\"Tom\"}"),
                buildCall("c3", "ghost", "{}")
        )));
        AssistantMessage out = HitlDelegateCallSupport.unwrapAssistant(session, buildTurn(session, runtime), resp);
        List<ToolCallRequest> calls = out.getToolCallRequestList();
        eq(3, calls.size(), "not invoke kept size");
        eq("search_tools", calls.get(0).getName(), "fixed tool kept");
        eq("echo", calls.get(1).getName(), "dynamic tool kept");
        eq("ghost", calls.get(2).getName(), "hallucination tool kept");
        pass();
    }

    private static void testUnwrapUnknownToolKept() {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(fakeTool("echo", null));
        FakeRuntime runtime = buildRuntime(manager);

        AssistantMessage resp = new AssistantMessage();
        resp.setToolCallRequestList(new ArrayList<>(Collections.singletonList(
                buildInvokeCall("call-1", "no-such-tool", Collections.emptyMap()))));
        AssistantMessage out = HitlDelegateCallSupport.unwrapAssistant(session, buildTurn(session, runtime), resp);
        eq(1, out.getToolCallRequestList().size(), "unknown tool kept size");
        eq(HitlDelegateCallSupport.INVOKE_TOOL, out.getToolCallRequestList().get(0).getName(), "unknown tool kept invoke_tool");
        pass();
    }

    private static void testUnwrapSelfRecursionKept() {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(fakeTool("invoke_tool", null));
        FakeRuntime runtime = buildRuntime(manager);

        AssistantMessage resp = new AssistantMessage();
        resp.setToolCallRequestList(new ArrayList<>(Collections.singletonList(
                buildInvokeCall("call-1", "invoke_tool", Collections.emptyMap()))));
        AssistantMessage out = HitlDelegateCallSupport.unwrapAssistant(session, buildTurn(session, runtime), resp);
        eq(HitlDelegateCallSupport.INVOKE_TOOL, out.getToolCallRequestList().get(0).getName(), "self recursion kept");
        pass();
    }

    private static void testUnwrapInvalidJsonKept() {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(fakeTool("echo", null));
        FakeRuntime runtime = buildRuntime(manager);

        AssistantMessage resp = new AssistantMessage();
        resp.setToolCallRequestList(new ArrayList<>(Collections.singletonList(
                buildCall("call-1", HitlDelegateCallSupport.INVOKE_TOOL, "{not-json"))));
        AssistantMessage out = HitlDelegateCallSupport.unwrapAssistant(session, buildTurn(session, runtime), resp);
        eq(HitlDelegateCallSupport.INVOKE_TOOL, out.getToolCallRequestList().get(0).getName(), "invalid json kept");
        pass();
    }

    private static void testUnwrapSchemaFailKept() {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(fakeTool("echo", objSchema(null, "name")));
        FakeRuntime runtime = buildRuntime(manager);

        // required name 缺失 → schema 校验失败 → 原样保留 invoke_tool 调用
        AssistantMessage resp = new AssistantMessage();
        resp.setToolCallRequestList(new ArrayList<>(Collections.singletonList(
                buildInvokeCall("call-1", "echo", Collections.emptyMap()))));
        AssistantMessage out = HitlDelegateCallSupport.unwrapAssistant(session, buildTurn(session, runtime), resp);
        eq(HitlDelegateCallSupport.INVOKE_TOOL, out.getToolCallRequestList().get(0).getName(), "schema fail kept");
        pass();
    }

    private static void testRewritePackAndToolsAndTail() {
        HitlAgentContext ctx = new HitlAgentContext();
        ctx.setDelegateFixedToolNames(Arrays.asList("calc"));
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(
                fakeTool("invoke_tool", null),
                fakeTool("calc", null),
                fakeTool("echo", objSchema(null, "name")),
                fakeTool("zebra", null));
        FakeRuntime runtime = buildRuntime(manager);

        // 历史 assistant 调用真实动态工具（modelReq 消息与 session.messageList 共享同一对象）
        AssistantMessage histAssistant = new AssistantMessage();
        histAssistant.setToolCallRequestList(new ArrayList<>(Collections.singletonList(
                buildCall("c1", "echo", "{\"name\":\"Tom\"}"))));
        session.getMessageList().add(HitlMessage.fromAiMessage(histAssistant));

        AiRequest req = new AiRequest();
        req.setToolList(new CopyOnWriteArrayList<>(Arrays.asList(
                fakeTool("invoke_tool", null),
                fakeTool("zebra", null),
                fakeTool("echo", objSchema(null, "name")),
                fakeTool("calc", null))));
        req.setMessageList(new CopyOnWriteArrayList<>(Arrays.asList(
                (AiMessage) new UserMessage("hello"),
                (AiMessage) histAssistant)));

        // 动态 system section（含 XML 特殊字符）
        HitlTurnContext turn = buildTurn(session, runtime);
        HitlDelegateCallSupport.collectDynamicSystemSection(turn,
                PromptSection.of(StdPromptSlot.SKILL_LIST, "skill <list> & docs"));

        HitlDelegateCallSupport.rewriteToolsAndAppendTail(session, turn, req);

        // tools 重写：固定集 = calc + invoke_tool，按 name 字典序
        List<ToolDefinition> tools = req.getToolList();
        eq(2, tools.size(), "rewritten tools size");
        eq("calc", tools.get(0).getName(), "tools sorted 0");
        eq("invoke_tool", tools.get(1).getName(), "tools sorted 1");

        // 封包：assistant echo → invoke_tool（copy 后替换，id 沿用）
        AiMessage msg1 = req.getMessageList().get(1);
        check(msg1 instanceof AssistantMessage, "assistant replaced");
        AssistantMessage packed = (AssistantMessage) msg1;
        check(packed != histAssistant, "assistant replaced with copy");
        eq("c1", packed.getToolCallRequestList().get(0).getId(), "packed id kept");
        eq("invoke_tool", packed.getToolCallRequestList().get(0).getName(), "packed name");
        eq("{\"arguments\":{\"name\":\"Tom\"},\"toolName\":\"echo\"}",
                packed.getToolCallRequestList().get(0).getArguments(), "packed arguments ordered bytes");

        // 尾消息：动态工具 zebra/echo + dynamic system section，XML 转义正确
        eq(3, req.getMessageList().size(), "tail appended");
        AiMessage tail = req.getMessageList().get(2);
        check(tail instanceof UserMessage, "tail is user message");
        String tailText = tail.text();
        check(tailText.contains("<runtime-context>"), "tail root tag");
        check(tailText.contains("<context-rule>"), "tail context rule tag");
        check(tailText.contains("call the fixed tool `invoke_tool`"), "tail context rule instruction");
        check(tailText.contains("<tool-definitions>"), "tail tool defs tag");
        check(tailText.contains("</runtime-context>"), "tail root close");
        check(tailText.contains("name=\"zebra\""), "dynamic tool zebra in tail");
        check(tailText.contains("name=\"echo\""), "dynamic tool echo in tail");
        check(tailText.indexOf("name=\"echo\"") < tailText.indexOf("name=\"zebra\""), "dynamic tools sorted by name");
        check(tailText.contains("<system-reminders>"), "tail system reminders tag");
        check(tailText.contains("skill &lt;list&gt; &amp; docs"), "tail xml escaped");

        // 历史对象不被修改（共享引用约束）
        eq("echo", histAssistant.getToolCallRequestList().get(0).getName(), "history untouched");
        pass();
    }

    private static void testRewriteFilterDuplicateExposedTools() {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(
                fakeTool("invoke_tool", null),
                fakeTool("echo", null));
        FakeRuntime runtime = buildRuntime(manager);

        AiRequest req = new AiRequest();
        req.setToolList(new CopyOnWriteArrayList<>(Arrays.asList(
                fakeTool("invoke_tool", null),
                // delegate 侧带 provider 前缀的 invoke_tool 与基座 invoke_tool 是同一工具
                fakeTool("app_context.invoke_tool", null),
                fakeTool("app_context.get_current_datetime", null))));
        req.setMessageList(new CopyOnWriteArrayList<>(Collections.singletonList(
                (AiMessage) new UserMessage("hello"))));

        HitlDelegateCallSupport.rewriteToolsAndAppendTail(session, buildTurn(session, runtime), req);

        // tools 固定集保留基座 invoke_tool（带前缀 invoke_tool 不判固定，由尾段过滤兜底）
        List<ToolDefinition> tools = req.getToolList();
        eq(1, tools.size(), "fixed tools size");
        eq("invoke_tool", tools.get(0).getName(), "base invoke_tool in tools");

        // 尾消息：带前缀 invoke_tool 被过滤，不重复暴露；真正的动态工具保留
        eq(2, req.getMessageList().size(), "tail appended");
        String tailText = req.getMessageList().get(1).text();
        check(!tailText.contains("app_context.invoke_tool"), "prefixed invoke_tool filtered from tail");
        check(tailText.contains("name=\"app_context.get_current_datetime\""), "real dynamic tool kept in tail");
        pass();
    }

    private static void testRewriteKeepFixedAndHallucination() {
        HitlAgentContext ctx = new HitlAgentContext();
        ctx.setDelegateFixedToolNames(Arrays.asList("calc"));
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(
                fakeTool("invoke_tool", null),
                fakeTool("calc", null));
        FakeRuntime runtime = buildRuntime(manager);

        AssistantMessage assistant = new AssistantMessage();
        assistant.setToolCallRequestList(new ArrayList<>(Arrays.asList(
                buildCall("c1", "search_tools", "{}"),
                buildCall("c2", "calc", "{}"),
                buildCall("c3", "ghost", "{}"))));

        AiRequest req = new AiRequest();
        req.setToolList(new CopyOnWriteArrayList<>(Arrays.asList(
                fakeTool("invoke_tool", null),
                fakeTool("search_tools", null),
                fakeTool("calc", null))));
        req.setMessageList(new CopyOnWriteArrayList<>(Collections.singletonList((AiMessage) assistant)));

        HitlDelegateCallSupport.rewriteToolsAndAppendTail(session, buildTurn(session, runtime), req);

        // 固定工具调用与幻觉工具名一律原样保留
        List<ToolCallRequest> calls = ((AssistantMessage) req.getMessageList().get(0)).getToolCallRequestList();
        eq(3, calls.size(), "kept calls size");
        eq("search_tools", calls.get(0).getName(), "fixed tool kept");
        eq("calc", calls.get(1).getName(), "configured fixed kept");
        eq("ghost", calls.get(2).getName(), "hallucination kept");
        // 无动态工具与动态 section：不追加尾消息
        eq(1, req.getMessageList().size(), "no tail appended");
        pass();
    }

    private static void testRewriteToolMessageNotPacked() {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(
                fakeTool("invoke_tool", null),
                fakeTool("echo", null));
        FakeRuntime runtime = buildRuntime(manager);

        AssistantMessage assistant = new AssistantMessage();
        assistant.setToolCallRequestList(new ArrayList<>(Collections.singletonList(
                buildCall("c1", "echo", "{\"name\":\"Tom\"}"))));
        ToolMessage toolMsg = new ToolMessage("t1", "tool result");
        toolMsg.setRequest(buildCall("c1", "echo", "{\"name\":\"Tom\"}"));

        AiRequest req = new AiRequest();
        req.setToolList(new CopyOnWriteArrayList<>(Arrays.asList(
                fakeTool("invoke_tool", null),
                fakeTool("echo", null))));
        req.setMessageList(new CopyOnWriteArrayList<>(Arrays.asList(
                (AiMessage) assistant, (AiMessage) toolMsg)));

        HitlDelegateCallSupport.rewriteToolsAndAppendTail(session, buildTurn(session, runtime), req);

        // ToolMessage 不封包：request 字段保持真实工具形态
        ToolMessage outTool = (ToolMessage) req.getMessageList().get(1);
        eq("echo", outTool.getRequest().getName(), "tool message not packed");
        eq("invoke_tool", ((AssistantMessage) req.getMessageList().get(0)).getToolCallRequestList().get(0).getName(),
                "assistant packed");
        pass();
    }

    private static void testRewriteNoDynamicTail() {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(
                fakeTool("invoke_tool", null),
                fakeTool("echo", null));
        FakeRuntime runtime = buildRuntime(manager);

        AssistantMessage assistant = new AssistantMessage();
        assistant.setToolCallRequestList(new ArrayList<>(Collections.singletonList(
                buildCall("c1", "echo", "{}"))));

        AiRequest req = new AiRequest();
        req.setToolList(new CopyOnWriteArrayList<>(Collections.singletonList(fakeTool("invoke_tool", null))));
        req.setMessageList(new CopyOnWriteArrayList<>(Collections.singletonList((AiMessage) assistant)));

        HitlDelegateCallSupport.rewriteToolsAndAppendTail(session, buildTurn(session, runtime), req);

        // 无动态工具与动态 section：不追加尾消息，但封包与 tools 重写仍然执行
        eq(1, req.getMessageList().size(), "no tail appended");
        eq("invoke_tool", ((AssistantMessage) req.getMessageList().get(0)).getToolCallRequestList().get(0).getName(),
                "packed still applied");
        eq(1, req.getToolList().size(), "tools rewritten");
        pass();
    }

    private static void testRewriteInvokeMissingSkip() {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession session = buildSession(ctx);
        FakeToolManager manager = new FakeToolManager(fakeTool("echo", null));
        FakeRuntime runtime = buildRuntime(manager);

        AssistantMessage assistant = new AssistantMessage();
        assistant.setToolCallRequestList(new ArrayList<>(Collections.singletonList(
                buildCall("c1", "echo", "{}"))));

        AiRequest req = new AiRequest();
        req.setToolList(new CopyOnWriteArrayList<>(Arrays.asList(
                fakeTool("echo", null),
                fakeTool("zebra", null))));
        req.setMessageList(new CopyOnWriteArrayList<>(Collections.singletonList((AiMessage) assistant)));

        HitlDelegateCallSupport.rewriteToolsAndAppendTail(session, buildTurn(session, runtime), req);

        // invoke_tool 缺失：整体跳过（不封包、不重写、不追加尾消息）
        eq(2, req.getToolList().size(), "tools not rewritten");
        eq(1, req.getMessageList().size(), "no tail appended");
        eq("echo", ((AssistantMessage) req.getMessageList().get(0)).getToolCallRequestList().get(0).getName(),
                "not packed");
        pass();
    }

    private static void testWrapCallBytesStable() {
        FakeToolManager manager = new FakeToolManager(fakeTool("echo", null));
        Set<String> fixedNames = new TreeSet<>();
        fixedNames.add("invoke_tool");
        ToolCallRequest call = buildCall("c1", "echo", "{\"name\":\"Tom\"}");
        ToolCallRequest w1 = HitlDelegateCallSupport.wrapCall(manager, fixedNames, call);
        ToolCallRequest w2 = HitlDelegateCallSupport.wrapCall(manager, fixedNames, call);
        eq(w1.getArguments(), w2.getArguments(), "wrap bytes stable");
        eq("{\"arguments\":{\"name\":\"Tom\"},\"toolName\":\"echo\"}", w1.getArguments(), "wrap bytes expected");
        pass();
    }
}
