package i2f.ai.std.agent;

import i2f.ai.std.agent.event.HitlAgentEvent;
import i2f.ai.std.agent.event.HitlAgentEventType;
import i2f.ai.std.agent.internal.HitlDelegateCallSupport;
import i2f.ai.std.agent.plugin.HitlTurnContext;
import i2f.ai.std.agent.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.plugin.prompt.PromptSection;
import i2f.ai.std.agent.plugin.prompt.StdPromptSlot;
import i2f.ai.std.agent.runtime.impl.DefaultHitlRuntimeContext;
import i2f.ai.std.agent.tool.impl.FullAccessHitlToolCallApprovalStrategy;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.schema.JsonSchema;
import i2f.ai.std.tool.schema.data.FunctionJsonSchema;

import java.util.*;

/**
 * enableDelegateCall 开/关对比集成验证（plain main 风格，无网络依赖）
 * <p>
 * 使用假 {@link AiModel}（脚本化响应）与假 {@link ToolManager} 驱动完整会话轮次，覆盖：
 * 开启主路径（固定 tools 字典序、动态 XML 尾消息不落历史、解包绝对透明、封包字节跨轮稳定）；
 * 关闭基线（与改造前行为一致）；退化场景（未注册 invoke_tool 整体跳过）；
 * enableMergeTopSystemMessage=true 组合；结构化输出固定集收纳。
 *
 * @author Ice2Faith
 * @date 2026/12/31
 * @desc 委托调用开/关对比集成验证
 */
public class HitlDelegateCallIntegrationTest {

    private static int passed = 0;

    public static void main(String[] args) throws Throwable {
        testEnabledMainPathAndByteStability();
        testDisabledBaseline();
        testDegradedNoInvokeTool();
        testMergeTopSystemMessage();
        testStructureResultTool();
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
            schema.setParameters(parameters);
            return schema;
        }

        @Override
        public Set<String> getTags() {
            return Collections.emptySet();
        }
    }

    /**
     * 测试工具管理器（listTools 全集 + callTool 记录真实执行）
     */
    public static class FakeToolManager implements ToolManager {
        private final List<ToolDefinition> tools = new ArrayList<>();
        private final List<String> calls = new ArrayList<>();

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
            String name = request == null ? null : request.getName();
            calls.add(name);
            return "result:" + name;
        }
    }

    /**
     * 脚本化模型：按顺序消费预设响应（超出脚本返回 STOP 兜底），记录每次发送请求
     */
    public static class ScriptModel implements AiModel {
        final List<AiRequest> requests = new ArrayList<>();
        final Queue<AssistantMessage> script = new LinkedList<>();

        ScriptModel(AssistantMessage... messages) {
            script.addAll(Arrays.asList(messages));
        }

        @Override
        public AssistantMessage generate(AiRequest req) {
            requests.add(req);
            if (script.isEmpty()) {
                return new AssistantMessage("script-empty", AssistantMessage.FinishReason.STOP);
            }
            return script.poll();
        }
    }

    // ///////////////////////////////////////////////
    // 助手

    private static HitlAgentContext baseContext() {
        HitlAgentContext ctx = new HitlAgentContext();
        ctx.setEnableSkills(false);
        ctx.setEnableSkillRecommend(false);
        ctx.setEnableRags(false);
        ctx.setEnablePositiveRag(false);
        ctx.setEnableLruTools(false);
        ctx.setEnableLruToolRecommend(false);
        ctx.setEnableRecycleToolMessage(false);
        ctx.setEnableRecycleToolArgument(false);
        ctx.setEnableTruncateHistory(false);
        ctx.setEnableSummaryHistory(false);
        ctx.setEnableMergeTopSystemMessage(false);
        ctx.setEnableParallelToolCalls(false);
        ctx.setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy());
        return ctx;
    }

    private static HitlAgent newAgent(AiModel model, ToolManager toolManager) {
        HitlAgent agent = new HitlAgent();
        DefaultHitlRuntimeContext runtime = new DefaultHitlRuntimeContext();
        runtime.setModel(model);
        runtime.setToolManager(toolManager);
        agent.setRuntimeContext(runtime);
        return agent;
    }

    private static HitlAgentSession driveSession(HitlAgent agent, HitlAgentContext ctx, List<HitlAgentEvent> events) {
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        session.onEvent(events::add);
        agent.append(session, new HitlRequest().user("hello"));
        return session;
    }

    private static FakeTool tool(String name, Map<String, Object> parameters) {
        return new FakeTool(name, "fake tool " + name, parameters);
    }

    /**
     * invoke_tool 定义壳（测试简化：参数 schema 不参与判定与 XML 序列化）
     */
    private static FakeTool invokeToolDef() {
        return tool(HitlDelegateCallSupport.INVOKE_TOOL, null);
    }

    /**
     * 动态工具 echo（required name 参数 schema，供解包时校验通过）
     */
    private static FakeTool echoToolDef() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", Collections.<String, Object>singletonMap(JsonSchema.SchemaField.TYPE,
                JsonSchema.SchemaType.STRING));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(JsonSchema.SchemaField.TYPE, JsonSchema.SchemaType.OBJECT);
        params.put(JsonSchema.SchemaField.PROPERTIES, props);
        params.put(JsonSchema.SchemaField.REQUIRED, Collections.singletonList("name"));
        return tool("echo", params);
    }

    /**
     * 全工具清单（invoke_tool + calc 配置固定 + echo/zebra 动态）
     */
    private static FakeToolManager standardManager() {
        return new FakeToolManager(invokeToolDef(), tool("calc", null), echoToolDef(), tool("zebra", null));
    }

    /**
     * 封包 JSON（ordered 序列化，键序字节稳定）
     */
    private static String packJson(String toolName, Map<String, Object> nested) {
        Map<String, Object> packet = new LinkedHashMap<>();
        packet.put(HitlDelegateCallSupport.KEY_ARGUMENTS, nested);
        packet.put(HitlDelegateCallSupport.KEY_TOOL_NAME, toolName);
        return HitlDelegateCallSupport.ORDERED_JSON_SERIALIZER.serialize(packet);
    }

    private static AssistantMessage invokeCall(String id, String toolName, Map<String, Object> nested) {
        AssistantMessage msg = new AssistantMessage("call tool", AssistantMessage.FinishReason.TOOL_CALL);
        ToolCallRequest call = new ToolCallRequest();
        call.setId(id);
        call.setName(HitlDelegateCallSupport.INVOKE_TOOL);
        call.setArguments(packJson(toolName, nested));
        msg.setToolCallRequestList(new ArrayList<>(Collections.singletonList(call)));
        return msg;
    }

    private static AssistantMessage directCall(String id, String name, String arguments) {
        AssistantMessage msg = new AssistantMessage("call tool", AssistantMessage.FinishReason.TOOL_CALL);
        ToolCallRequest call = new ToolCallRequest();
        call.setId(id);
        call.setName(name);
        call.setArguments(arguments);
        msg.setToolCallRequestList(new ArrayList<>(Collections.singletonList(call)));
        return msg;
    }

    private static List<String> toolNames(AiRequest req) {
        List<String> ret = new ArrayList<>();
        if (req != null && req.getToolList() != null) {
            for (ToolDefinition def : req.getToolList()) {
                if (def != null) {
                    ret.add(def.getName());
                }
            }
        }
        return ret;
    }

    private static String lastUserText(AiRequest req) {
        if (req == null || req.getMessageList() == null) {
            return null;
        }
        List<AiMessage> list = req.getMessageList();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i) instanceof UserMessage) {
                return list.get(i).text();
            }
        }
        return null;
    }

    private static List<ToolCallRequest> assistantCalls(AiRequest req) {
        List<ToolCallRequest> ret = new ArrayList<>();
        if (req == null || req.getMessageList() == null) {
            return ret;
        }
        for (AiMessage msg : req.getMessageList()) {
            if (msg instanceof AssistantMessage) {
                List<ToolCallRequest> calls = ((AssistantMessage) msg).getToolCallRequestList();
                if (calls != null) {
                    ret.addAll(calls);
                }
            }
        }
        return ret;
    }

    private static List<ToolCallRequest> eventToolCalls(List<HitlAgentEvent> events, String type) {
        List<ToolCallRequest> ret = new ArrayList<>();
        for (HitlAgentEvent event : events) {
            if (event != null && type.equals(event.getType()) && event.getData() instanceof ToolCallRequest) {
                ret.add((ToolCallRequest) event.getData());
            }
        }
        return ret;
    }

    private static String textOf(HitlMessage msg) {
        if (msg == null) {
            return null;
        }
        AiMessage ai = msg.toAiMessage();
        return ai == null ? null : ai.text();
    }

    private static PromptContributor sectionContributor(final String name, final PromptSection... sections) {
        return new PromptContributor() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public int order() {
                return 1;
            }

            @Override
            public List<PromptSection> contribute(HitlTurnContext ctx) {
                return Arrays.asList(sections);
            }
        };
    }

    private static PromptSection dynamicSection(String content) {
        return PromptSection.of(StdPromptSlot.DYNAMIC_TURN, 0, content, HitlAgentEventType.ECHO_SYSTEM_INJECT);
    }

    private static PromptSection stableSection(String content) {
        return PromptSection.of(StdPromptSlot.STABLE_SYSTEM, 0, content, HitlAgentEventType.ECHO_SYSTEM_INJECT);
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

    /**
     * 开启主路径：固定 tools 字典序 + 动态 XML 尾消息不落历史 + 解包绝对透明 + 封包字节跨轮稳定
     */
    private static void testEnabledMainPathAndByteStability() {
        HitlAgentContext ctx = baseContext();
        ctx.setDelegateFixedToolNames(Arrays.asList("calc"));
        FakeToolManager manager = standardManager();
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("name", "Tom");
        String expectedPack = packJson("echo", nested);
        ScriptModel model = new ScriptModel(
                invokeCall("call-1", "echo", nested),
                invokeCall("call-2", "echo", nested),
                new AssistantMessage("done", AssistantMessage.FinishReason.STOP));
        HitlAgent agent = newAgent(model, manager);
        agent.plugins(sectionContributor("prompt:dynamic:echo", dynamicSection("skill <list> & docs")));
        List<HitlAgentEvent> events = new ArrayList<>();
        HitlAgentSession session = driveSession(agent, ctx, events);

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "run finish");
        eq(3, model.requests.size(), "three model rounds");

        // 轮 1：tools 固定集（calc + invoke_tool）按 name 字典序；动态尾消息含 XML 结构
        AiRequest req0 = model.requests.get(0);
        eq(Arrays.asList("calc", "invoke_tool"), toolNames(req0), "round1 fixed tools dict order");
        String tail0 = lastUserText(req0);
        check(tail0 != null && tail0.contains("<runtime-context>"), "round1 tail root");
        check(tail0.contains("<tool name=\"echo\""), "round1 tail dynamic tool schema");
        check(tail0.contains("skill &lt;list&gt; &amp; docs"), "round1 tail xml escape");
        for (HitlMessage item : session.getMessageList()) {
            String text = textOf(item);
            check(text == null || !text.contains("runtime-context"), "tail not in session history");
        }

        // 绝对透明：REQUEST_TOOL 事件与执行均为真实工具（invoke_tool 不出现在用户视角）
        List<ToolCallRequest> reqEvents = eventToolCalls(events, HitlAgentEventType.REQUEST_TOOL);
        eq(2, reqEvents.size(), "two request tool events");
        for (ToolCallRequest call : reqEvents) {
            eq("echo", call.getName(), "request tool event real name");
        }
        eq(Arrays.asList("echo", "echo"), manager.calls, "real tools executed");

        // 字节稳定：轮 2 发送视图 = 历史 assistant（封包）+ 动态尾消息 + 本轮响应（解包回真实工具）
        AiRequest req1 = model.requests.get(1);
        List<ToolCallRequest> histCalls1 = assistantCalls(req1);
        eq(2, histCalls1.size(), "round2 history pack + response unwrap");
        eq(HitlDelegateCallSupport.INVOKE_TOOL, histCalls1.get(0).getName(), "round2 history packed invoke_tool");
        eq(expectedPack, histCalls1.get(0).getArguments(), "round2 packet bytes stable");
        eq("echo", histCalls1.get(1).getName(), "round2 response unwrapped real tool");
        eq("{\"name\":\"Tom\"}", histCalls1.get(1).getArguments(), "round2 response arguments normalized");
        // 轮 3 发送视图：两条历史 assistant 封包字节与模型原始封包完全一致
        AiRequest req2 = model.requests.get(2);
        List<ToolCallRequest> histCalls2 = assistantCalls(req2);
        eq(2, histCalls2.size(), "round3 two history assistant calls");
        eq(expectedPack, histCalls2.get(0).getArguments(), "round3 packet 1 bytes stable");
        eq(expectedPack, histCalls2.get(1).getArguments(), "round3 packet 2 bytes stable");
        pass();
    }

    /**
     * 关闭基线：请求 tools 为全集、无动态尾消息，行为与改造前一致
     */
    private static void testDisabledBaseline() {
        HitlAgentContext ctx = baseContext();
        ctx.setEnableDelegateCall(false);
        FakeToolManager manager = standardManager();
        ScriptModel model = new ScriptModel(
                directCall("call-1", "echo", "{\"name\":\"Tom\"}"),
                new AssistantMessage("done", AssistantMessage.FinishReason.STOP));
        HitlAgent agent = newAgent(model, manager);
        List<HitlAgentEvent> events = new ArrayList<>();
        HitlAgentSession session = driveSession(agent, ctx, events);

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "baseline run finish");
        eq(2, model.requests.size(), "baseline two model rounds");
        AiRequest req0 = model.requests.get(0);
        eq(Arrays.asList("invoke_tool", "calc", "echo", "zebra"), toolNames(req0), "baseline tools full set");
        // 无尾消息：仅 user 消息 + 模型响应（inferRound 既有行为在 generate 返回后将 resp 追加回请求视图）
        eq(2, req0.getMessageList().size(), "baseline no tail message");
        eq("hello", req0.getMessageList().get(0).text(), "baseline only user message");
        check(req0.getMessageList().get(1) instanceof AssistantMessage, "baseline second is model response");
        eq(Arrays.asList("echo"), manager.calls, "baseline tool executed");
        List<ToolCallRequest> reqEvents = eventToolCalls(events, HitlAgentEventType.REQUEST_TOOL);
        eq(1, reqEvents.size(), "baseline one request tool event");
        eq("echo", reqEvents.get(0).getName(), "baseline request tool name");
        pass();
    }

    /**
     * 退化场景：enableDelegateCall=true 但 ToolManager 未注册 invoke_tool → rewrite 整体跳过
     */
    private static void testDegradedNoInvokeTool() {
        HitlAgentContext ctx = baseContext();
        FakeToolManager manager = new FakeToolManager(tool("calc", null), echoToolDef(), tool("zebra", null));
        ScriptModel model = new ScriptModel(
                directCall("call-1", "echo", "{\"name\":\"Tom\"}"),
                new AssistantMessage("done", AssistantMessage.FinishReason.STOP));
        HitlAgent agent = newAgent(model, manager);
        List<HitlAgentEvent> events = new ArrayList<>();
        HitlAgentSession session = driveSession(agent, ctx, events);

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "degraded run finish");
        AiRequest req0 = model.requests.get(0);
        eq(Arrays.asList("calc", "echo", "zebra"), toolNames(req0), "degraded tools full set unchanged");
        // 无尾消息：仅 user 消息 + 模型响应（inferRound 既有行为在 generate 返回后将 resp 追加回请求视图）
        eq(2, req0.getMessageList().size(), "degraded no tail message");
        check(req0.getMessageList().get(1) instanceof AssistantMessage, "degraded second is model response");
        eq(Arrays.asList("echo"), manager.calls, "degraded tool executed");
        pass();
    }

    /**
     * 组合场景：enableMergeTopSystemMessage=true 与委托改造共存（merge 置顶先于 rewrite，无冲突）
     */
    private static void testMergeTopSystemMessage() {
        HitlAgentContext ctx = baseContext();
        ctx.setEnableMergeTopSystemMessage(true);
        ctx.setDelegateFixedToolNames(Arrays.asList("calc"));
        FakeToolManager manager = standardManager();
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("name", "Tom");
        ScriptModel model = new ScriptModel(
                invokeCall("call-1", "echo", nested),
                new AssistantMessage("done", AssistantMessage.FinishReason.STOP));
        HitlAgent agent = newAgent(model, manager);
        agent.plugins(
                sectionContributor("prompt:stable:a", stableSection("stable-a")),
                sectionContributor("prompt:dynamic:b", dynamicSection("skill <list> & docs")));
        List<HitlAgentEvent> events = new ArrayList<>();
        HitlAgentSession session = driveSession(agent, ctx, events);

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "merge run finish");
        AiRequest req0 = model.requests.get(0);
        check(req0.getMessageList().size() >= 2, "merge has prefix and tail");
        AiMessage head = req0.getMessageList().get(0);
        check(head instanceof SystemMessage, "merge head is system message");
        check(head.text().contains("<system_scope>") && head.text().contains("stable-a"),
                "merge stable sections merged to top");
        String tail = lastUserText(req0);
        check(tail != null && tail.contains("<runtime-context>"), "merge tail appended after merge");
        check(tail.contains("skill &lt;list&gt; &amp; docs"), "merge tail xml escape");
        eq(Arrays.asList("echo"), manager.calls, "merge tool executed");
        pass();
    }

    /**
     * 结构化输出：structureResultTool 纳入固定集并参与字典序，结果存储成功且不经过 ToolManager
     */
    private static void testStructureResultTool() {
        HitlAgentContext ctx = baseContext();
        ctx.setEnableStructureResult(true);
        ctx.setStructureResultType(String.class);
        ctx.setDelegateFixedToolNames(Arrays.asList("calc"));
        FakeToolManager manager = standardManager();
        final List<AiRequest> captured = new ArrayList<>();
        AiModel dynamicModel = new AiModel() {
            int round = 0;

            @Override
            public AssistantMessage generate(AiRequest req) {
                captured.add(req);
                round++;
                if (round == 2) {
                    // 第二轮：tools 中出现 result_store 工具，模型调用它存储结构化结果
                    for (ToolDefinition def : req.getToolList()) {
                        if (def != null && def.getName() != null && def.getName().startsWith("result_store_")) {
                            return directCall("sr-1", def.getName(),
                                    "{\"data\":\"hello\",\"success\":true,\"message\":\"\"}");
                        }
                    }
                }
                return new AssistantMessage("done", AssistantMessage.FinishReason.STOP);
            }
        };
        HitlAgent agent = newAgent(dynamicModel, manager);
        List<HitlAgentEvent> events = new ArrayList<>();
        HitlAgentSession session = driveSession(agent, ctx, events);

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "structure run finish");
        check(session.getStructureResult() != null, "structure result stored");
        // 第二轮请求 tools：固定集（calc + invoke_tool）+ structureResultTool，按 name 字典序
        eq(3, captured.size(), "structure three model rounds");
        List<String> round2Tools = toolNames(captured.get(1));
        eq(3, round2Tools.size(), "structure round2 fixed tools size");
        eq("calc", round2Tools.get(0), "structure round2 tools 0");
        eq("invoke_tool", round2Tools.get(1), "structure round2 tools 1");
        check(round2Tools.get(2).startsWith("result_store_"), "structure round2 tools 2 result store");
        // 结构化临时工具经 bindMethod 直接执行，不经过 ToolManager
        eq(Collections.emptyList(), manager.calls, "structure tool not via tool manager");
        pass();
    }
}
