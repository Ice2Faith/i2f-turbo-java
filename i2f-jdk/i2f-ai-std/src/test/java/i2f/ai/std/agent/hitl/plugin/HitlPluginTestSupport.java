package i2f.ai.std.agent.hitl.plugin;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.event.HitlAgentEvent;
import i2f.ai.std.agent.hitl.plugin.model.ModelCallAround;
import i2f.ai.std.agent.hitl.plugin.model.ModelCallChain;
import i2f.ai.std.agent.hitl.plugin.tool.ToolCallAround;
import i2f.ai.std.agent.hitl.plugin.tool.ToolCallChain;
import i2f.ai.std.agent.hitl.runtime.impl.DefaultHitlRuntimeContext;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.ToolManagerContract;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.schema.data.FunctionJsonSchema;

import java.util.*;

/**
 * HitlAgent 插件机制单元测试公共支撑组件
 * <p>
 * 提供断言辅助、测试夹具构造与假实现（插件 / 工具 / 工具管理器 / 模型），
 * 由插件机制相关测试类共享复用。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 插件机制单测辅助与假实现
 */
class HitlPluginTestSupport {

    static int passed = 0;

    protected HitlPluginTestSupport() {
    }

    static void pass() {
        passed++;
    }

    static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("ASSERT FAIL: " + message);
        }
    }

    static void eq(Object expected, Object actual, String message) {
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

    static void same(Object expected, Object actual, String message) {
        if (expected != actual) {
            throw new AssertionError("ASSERT FAIL: " + message + ", expected same instance");
        }
    }

    static HitlAgentContext baseContext() {
        HitlAgentContext ctx = new HitlAgentContext();
        ctx.setEnableTools(false);
        ctx.setEnableLruTools(false);
        ctx.setEnableSkills(false);
        ctx.setEnableSkillRecommend(false);
        ctx.setEnableRags(false);
        ctx.setEnablePositiveRag(false);
        ctx.setEnableTruncateHistory(false);
        ctx.setEnableKeepHistoryList(true);
        ctx.setEnableRecycleToolMessage(false);
        ctx.setEnableRecycleToolArgument(false);
        ctx.setEnableParallelToolCalls(false);
        ctx.setEnableEchoRequestPayload(false);
        ctx.setEnableAutoContinueSummary(false);
        return ctx;
    }

    static HitlAgent newAgent(AiModel model, ToolManager toolManager) {
        HitlAgent agent = new HitlAgent();
        DefaultHitlRuntimeContext runtime = new DefaultHitlRuntimeContext();
        runtime.setModel(model);
        runtime.setToolManager(toolManager);
        agent.setRuntimeContext(runtime);
        return agent;
    }

    static ModelCallAround around(final String label, final int order, final List<String> trace) {
        final String name = "model:around:" + order;
        return new ModelCallAround() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public int order() {
                return order;
            }

            @Override
            public AssistantMessage invoke(HitlTurnContext ctx, AiRequest req, ModelCallChain next) throws Throwable {
                trace.add(label + ":in");
                try {
                    return next.proceed(req);
                } finally {
                    trace.add(label + ":out");
                }
            }
        };
    }

    static ToolCallAround toolAround(final String label, final int order, final List<String> trace) {
        return new ToolCallAround() {
            @Override
            public String name() {
                return "tool:around:" + order;
            }

            @Override
            public int order() {
                return order;
            }

            @Override
            public Object callTool(HitlTurnContext ctx, ToolBaseCallRequest request,
                                   ToolManagerContract manager, ToolCallChain next) throws Throwable {
                if (trace != null) {
                    trace.add(label + ":in");
                }
                try {
                    return next.proceed(request);
                } finally {
                    if (trace != null) {
                        trace.add(label + ":out");
                    }
                }
            }
        };
    }

    static HitlMessage customMessage(String text) {
        HitlMessage msg = new HitlMessage();
        msg.setType("custom");
        msg.setUser(new UserMessage(text));
        return msg;
    }

    static HitlMessage userMessage(String text) {
        return HitlMessage.fromAiMessage(new UserMessage(text));
    }

    static ToolCallRequest call(String id, String name, String args) {
        ToolCallRequest req = new ToolCallRequest();
        req.setId(id);
        req.setName(name);
        req.setArguments(args);
        return req;
    }

    static AssistantMessage assistantToolCall(String id, String name, String args) {
        AssistantMessage msg = new AssistantMessage("call tool", AssistantMessage.FinishReason.TOOL_CALL);
        List<ToolCallRequest> calls = new ArrayList<>();
        calls.add(call(id, name, args));
        msg.setToolCallRequestList(calls);
        return msg;
    }

    static String textOf(HitlMessage msg) {
        if (msg == null) {
            return null;
        }
        AiMessage ai = msg.toAiMessage();
        return ai == null ? null : ai.text();
    }

    static String eventMessageText(HitlAgentEvent event) {
        Object data = event == null ? null : event.getData();
        if (data instanceof HitlMessage) {
            return textOf((HitlMessage) data);
        }
        return null;
    }

    static boolean containsMessageText(AiRequest req, String text) {
        if (req == null || req.getMessageList() == null) {
            return false;
        }
        for (AiMessage msg : req.getMessageList()) {
            if (msg != null && text.equals(msg.text())) {
                return true;
            }
        }
        return false;
    }

    static List<HitlAgentEvent> eventsOfType(List<HitlAgentEvent> events, String type) {
        List<HitlAgentEvent> ret = new ArrayList<>();
        for (HitlAgentEvent event : events) {
            if (event != null && type.equals(event.getType())) {
                ret.add(event);
            }
        }
        return ret;
    }

    static List<String> toolNames(List<ToolDefinition> tools) {
        List<String> ret = new ArrayList<>();
        if (tools != null) {
            for (ToolDefinition tool : tools) {
                if (tool != null) {
                    ret.add(tool.getName());
                }
            }
        }
        return ret;
    }

    static class NamedPlugin implements HitlAgentPlugin {
        private final String name;
        private final int order;

        NamedPlugin(String name, int order) {
            this.name = name;
            this.order = order;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public int order() {
            return order;
        }
    }

    static class FakeTool implements ToolDefinition {
        private final String name;
        private final Set<String> tags;

        FakeTool(String name, String... tags) {
            this.name = name;
            this.tags = new java.util.HashSet<>(Arrays.asList(tags));
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getDescription() {
            return "fake tool " + name;
        }

        @Override
        public FunctionJsonSchema getJsonSchema() {
            return null;
        }

        @Override
        public Set<String> getTags() {
            return tags;
        }
    }

    static ToolDefinition tool(String name, String... tags) {
        return new FakeTool(name, tags);
    }

    static class FakeToolManager implements ToolManager {
        private final List<ToolDefinition> tools;
        final List<String> calls = new ArrayList<>();
        private Object result;

        FakeToolManager(ToolDefinition... tools) {
            this.tools = new ArrayList<>(Arrays.asList(tools));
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
            return result != null ? result : "tool-result:" + name;
        }
    }

    static class FakeModel implements AiModel {
        final List<AiRequest> requests = new ArrayList<>();
        private final Queue<AssistantMessage> responses = new LinkedList<>();
        private final List<String> trace;

        FakeModel(String... texts) {
            this((List<String>) null);
            for (String text : texts) {
                responses.add(new AssistantMessage(text, AssistantMessage.FinishReason.STOP));
            }
        }

        FakeModel(List<String> trace) {
            this.trace = trace;
        }

        FakeModel script(AssistantMessage... messages) {
            responses.addAll(Arrays.asList(messages));
            return this;
        }

        @Override
        public AssistantMessage generate(AiRequest req) {
            requests.add(req);
            if (trace != null) {
                trace.add("model");
            }
            if (!responses.isEmpty()) {
                return responses.poll();
            }
            return new AssistantMessage("default-reply", AssistantMessage.FinishReason.STOP);
        }
    }
}
