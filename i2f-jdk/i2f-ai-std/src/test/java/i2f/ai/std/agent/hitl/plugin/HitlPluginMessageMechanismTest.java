package i2f.ai.std.agent.hitl.plugin;

import i2f.ai.std.agent.hitl.*;
import i2f.ai.std.agent.hitl.event.HitlAgentEvent;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.plugin.approval.ApprovalPolicy;
import i2f.ai.std.agent.hitl.plugin.compress.CompressDecision;
import i2f.ai.std.agent.hitl.plugin.compress.HistoryCompressPolicy;
import i2f.ai.std.agent.hitl.plugin.message.HitlMessageStage;
import i2f.ai.std.agent.hitl.plugin.message.MessageCodec;
import i2f.ai.std.agent.hitl.plugin.message.MessageLifecycleHook;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSection;
import i2f.ai.std.agent.hitl.runtime.impl.ContextHitlRuntimeContext;
import i2f.ai.std.agent.hitl.runtime.impl.DefaultHitlRuntimeContext;
import i2f.ai.std.agent.hitl.runtime.impl.DelegatingHitlRuntimeContext;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.context.impl.ListableNamingContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static i2f.ai.std.agent.hitl.plugin.HitlPluginTestSupport.*;

/**
 * HitlAgent 消息阶段与历史压缩/审批插件机制单元测试（plain main 风格，无网络依赖）
 * <p>
 * 覆盖：消息生命周期阶段钩子与观察隔离、历史压缩决策与归档、默认压缩策略、
 * 审批策略与旧策略回退、自定义消息编解码、运行时插件合并优先级、异常分级（fail-fast / failOpen）。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 消息与审批插件机制单元测试
 */
class HitlPluginMessageMechanismTest {

    protected HitlPluginMessageMechanismTest() {
    }

    static void runAll() throws Throwable {
        testMessageStagesAndObservationIsolation();
        testHistoryCompressDecisionAndArchive();
        testDefaultHistoryCompressPolicy();
        testApprovalPolicyAndLegacyStrategy();
        testMessageCodec();
        testRuntimePluginMergePriority();
        testFailFastAndFailOpen();
    }

    private static void testMessageStagesAndObservationIsolation() {
        List<String> stages = new ArrayList<>();
        HitlAgent agent = newAgent(new FakeModel("reply"), null);
        MessageLifecycleHook thrower = new MessageLifecycleHook() {
            @Override
            public String name() {
                return "hook:thrower";
            }

            @Override
            public int order() {
                return 1;
            }

            @Override
            public void onMessage(HitlMessageStage stage, HitlTurnContext ctx, HitlMessage msg) {
                throw new IllegalStateException("hook boom");
            }
        };
        MessageLifecycleHook recorder = new MessageLifecycleHook() {
            @Override
            public String name() {
                return "hook:recorder";
            }

            @Override
            public int order() {
                return 10;
            }

            @Override
            public void onMessage(HitlMessageStage stage, HitlTurnContext ctx, HitlMessage msg) {
                stages.add(stage.name() + ":" + (msg == null ? "null" : msg.getType()));
            }
        };
        agent.plugins(thrower, recorder);

        HitlAgentContext ctx = baseContext();
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        List<HitlAgentEvent> events = new ArrayList<>();
        session.onEvent(events::add);
        agent.append(session, new HitlRequest().user("hello"));

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "observation isolation keeps finish");
        eq(Arrays.asList(
                "APPEND_ENQUEUED:user",
                "INTERJECT_DELIVERED:user",
                "HISTORY_READY:user",
                "ASSISTANT_RECEIVED:assistant",
                "TURN_FINISHED:null"
        ), stages, "message lifecycle stage sequence");
        check(!eventsOfType(events, HitlAgentEventType.ECHO_ERROR).isEmpty(), "hook exception emits echo_error");
        pass();
    }

    private static void testHistoryCompressDecisionAndArchive() {
        final List<String> policyCalls = new ArrayList<>();
        final List<String> stageCalls = new ArrayList<>();
        HitlAgent agent = newAgent(new FakeModel(), null);
        agent.plugins(historyCompressPlugins(policyCalls, stageCalls));

        HitlAgentContext ctx = baseContext();
        HitlRequest req = new HitlRequest();
        req.system("sys");
        req.user("u1");
        req.user("u2");
        HitlAgentSession session = agent.createSession(req, ctx);
        HitlMessage originalU1 = session.getMessageList().get(1);

        boolean compressed = agent.applyHistoryCompress(session);
        check(compressed, "compress triggered");
        eq(Arrays.asList("p1", "p2"), policyCalls, "first triggered policy wins");
        eq(3, session.getMessageList().size(), "compressed message count");
        eq("system", session.getMessageList().get(0).getType(), "kept system");
        eq("sys", textOf(session.getMessageList().get(0)), "kept system text");
        eq("user", session.getMessageList().get(1).getType(), "kept last user");
        eq("u2", textOf(session.getMessageList().get(1)), "kept last user text");
        eq("user", session.getMessageList().get(2).getType(), "appended summary message");
        eq("summary-text", textOf(session.getMessageList().get(2)), "summary message text");
        eq(1, session.historyList().size(), "archived discarded count");
        eq("u1", textOf(session.historyList().get(0)), "archived discarded text");
        check(session.historyList().get(0) != originalU1, "archived message is deep copy");
        eq(Arrays.asList("HISTORY_ARCHIVED:u1", "HISTORY_COMPRESSED:null"), stageCalls, "compress stage hooks");
        pass();
    }

    /**
     * 构造历史压缩测试插件：三个压缩策略（p2 首个触发）与阶段记录钩子
     */
    private static HitlAgentPlugin[] historyCompressPlugins(final List<String> policyCalls,
                                                            final List<String> stageCalls) {
        HistoryCompressPolicy p1 = new HistoryCompressPolicy() {
            @Override
            public String name() {
                return "compress:p1";
            }

            @Override
            public int order() {
                return 1;
            }

            @Override
            public CompressDecision decide(HitlTurnContext ctx, List<HitlMessage> history) {
                policyCalls.add("p1");
                return CompressDecision.notTriggered();
            }
        };
        HistoryCompressPolicy p2 = new HistoryCompressPolicy() {
            @Override
            public String name() {
                return "compress:p2";
            }

            @Override
            public int order() {
                return 2;
            }

            @Override
            public CompressDecision decide(HitlTurnContext ctx, List<HitlMessage> history) {
                policyCalls.add("p2");
                List<HitlMessage> keep = new ArrayList<>();
                keep.add(history.get(0));
                keep.add(history.get(history.size() - 1));
                CompressDecision decision = CompressDecision.triggered(keep);
                decision.setSummaryMessage(userMessage("summary-text"));
                decision.setReason("test");
                return decision;
            }
        };
        HistoryCompressPolicy p3 = new HistoryCompressPolicy() {
            @Override
            public String name() {
                return "compress:p3";
            }

            @Override
            public int order() {
                return 3;
            }

            @Override
            public CompressDecision decide(HitlTurnContext ctx, List<HitlMessage> history) {
                policyCalls.add("p3");
                return CompressDecision.triggered(new ArrayList<HitlMessage>());
            }
        };
        MessageLifecycleHook stageHook = new MessageLifecycleHook() {
            @Override
            public String name() {
                return "hook:stage-recorder";
            }

            @Override
            public int order() {
                return 10;
            }

            @Override
            public void onMessage(HitlMessageStage stage, HitlTurnContext ctx, HitlMessage msg) {
                stageCalls.add(stage.name() + ":" + (msg == null ? "null" : textOf(msg)));
            }
        };
        return new HitlAgentPlugin[]{p1, p2, p3, stageHook};
    }

    private static void testDefaultHistoryCompressPolicy() {
        HitlAgent agent = newAgent(new FakeModel(), null);
        HitlAgentContext ctx = baseContext();
        ctx.setEnableTruncateHistory(true);
        ctx.setEnableSummaryHistory(false);
        ctx.setMaxHistoryCount(1);
        ctx.setEnableKeepHistoryList(true);
        HitlRequest req = new HitlRequest();
        req.system("s");
        req.user("u1");
        req.add(new AssistantMessage("a1", AssistantMessage.FinishReason.STOP));
        req.user("u2");
        HitlAgentSession session = agent.createSession(req, ctx);

        boolean compressed = agent.applyHistoryCompress(session);
        check(compressed, "default policy triggered");
        List<String> texts = new ArrayList<>();
        for (HitlMessage m : session.getMessageList()) {
            texts.add(textOf(m));
        }
        eq(Arrays.asList("s", "u1"), texts, "default truncate keep first system/user");
        eq(2, session.historyList().size(), "default archive discarded");
        eq("a1", textOf(session.historyList().get(0)), "archive 0");
        eq("u2", textOf(session.historyList().get(1)), "archive 1");
        pass();
    }

    private static void testApprovalPolicyAndLegacyStrategy() {
        HitlAgentContext ctx = baseContext();
        ctx.setEnableTools(true);
        ctx.setEnableLruTools(false);
        ctx.setToolCallApprovalStrategy(new HitlToolCallApprovalStrategy() {
            @Override
            public boolean needApproval(ToolCallRequest call, ToolDefinition def, HitlAgentContext agentContext) {
                return false;
            }
        });
        FakeToolManager manager = new FakeToolManager(tool("danger"));
        FakeModel model = new FakeModel();
        model.script(
                assistantToolCall("call-1", "danger", "{}"),
                new AssistantMessage("done", AssistantMessage.FinishReason.STOP)
        );
        HitlAgent agent = newAgent(model, manager);
        agent.plugins(new ApprovalPolicy() {
            @Override
            public String name() {
                return "approval:always";
            }

            @Override
            public int order() {
                return 1;
            }

            @Override
            public boolean needApproval(HitlTurnContext turn, ToolCallRequest call, ToolDefinition def) {
                return "danger".equals(call.getName());
            }
        });
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        List<HitlAgentEvent> events = new ArrayList<>();
        session.onEvent(events::add);
        agent.append(session, new HitlRequest().user("go"));

        eq(HitlAgentSession.RunStatus.approval, session.getRunStatus(), "approval paused");
        eq(1, session.getToolCallApprovalList().size(), "approval item count");
        eq("call-1", session.getToolCallApprovalList().get(0).getId(), "approval id");
        check(session.getToolCallApprovalList().get(0).isReject(), "approval preset reject");
        eq(1, eventsOfType(events, HitlAgentEventType.ACTION_APPROVAL_REQUIRED).size(), "approval event emitted");
        eq(0, manager.calls.size(), "tool not called before approval resolution");

        agent.resolveApproval(session, Collections.<HitlToolCallApproval>emptyList());
        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "resume finish after approval");
        eq(Collections.singletonList("danger"), manager.calls, "tool executed after approval");
        eq("done", textOf(session.last()), "second model response");
        HitlMessage toolMsg = null;
        for (HitlMessage m : session.getMessageList()) {
            if (HitlMessage.Type.tool.equals(m.getType())) {
                toolMsg = m;
            }
        }
        check(toolMsg != null, "tool result appended");
        eq("tool-result:danger", textOf(toolMsg), "tool result text");
        pass();
    }

    private static void testMessageCodec() {
        HitlAgent agent = newAgent(new FakeModel(), null);
        MessageCodec codec = new MessageCodec() {
            @Override
            public String name() {
                return "codec:custom";
            }

            @Override
            public String type() {
                return "custom";
            }

            @Override
            public AiMessage toAiMessage(HitlMessage msg) {
                return msg.getUser();
            }

            @Override
            public HitlMessage fromAiMessage(AiMessage msg) {
                if (msg instanceof UserMessage && ((UserMessage) msg).getText() != null
                        && ((UserMessage) msg).getText().startsWith("custom:")) {
                    return customMessage(((UserMessage) msg).getText());
                }
                return null;
            }

            @Override
            public HitlMessage copy(HitlMessage msg) {
                return customMessage(msg == null || msg.getUser() == null ? null : msg.getUser().getText());
            }
        };
        agent.plugins(codec);

        HitlAgentContext ctx = baseContext();
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        HitlMessage custom = customMessage("hello-custom");

        AiMessage ai = agent.toAiMessage(session, custom);
        check(ai instanceof UserMessage, "codec toAiMessage returns user message");
        eq("hello-custom", ai.text(), "codec toAiMessage text");

        HitlMessage from = agent.fromAiMessage(session, new UserMessage("custom:abc"));
        eq("custom", from.getType(), "codec fromAiMessage custom type");
        eq("custom:abc", from.getUser().getText(), "codec fromAiMessage payload");
        HitlMessage fallback = agent.fromAiMessage(session, new UserMessage("plain"));
        eq(HitlMessage.Type.user, fallback.getType(), "codec miss fallback to builtin");

        HitlMessage copied = agent.copyMessage(session, custom);
        check(copied != custom, "codec copy returns new instance");
        eq("custom", copied.getType(), "codec copy type");
        eq("hello-custom", copied.getUser().getText(), "codec copy content");
        pass();
    }

    private static void testRuntimePluginMergePriority() {
        HitlAgent agent = new HitlAgent();
        DefaultHitlRuntimeContext runtime = new DefaultHitlRuntimeContext();
        NamedPlugin sharedContainer = new NamedPlugin("shared", 1);
        NamedPlugin containerOnly = new NamedPlugin("containerOnly", 1);
        runtime.setPlugins(HitlPluginRegistry.of(sharedContainer, containerOnly));
        runtime.setModel(new FakeModel());
        agent.setRuntimeContext(runtime);
        NamedPlugin sharedAgent = new NamedPlugin("shared", 1);
        NamedPlugin agentOnly = new NamedPlugin("agentOnly", 1);
        agent.plugins(sharedAgent, agentOnly);

        HitlAgentContext ctx = baseContext();
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        NamedPlugin sharedSession = new NamedPlugin("shared", 1);
        NamedPlugin sessionOnly = new NamedPlugin("sessionOnly", 1);
        session.plugins(sharedSession, sessionOnly);

        HitlPipeline pipeline = agent.resolvePipeline(session);
        same(sharedSession, pipeline.registry().pluginOfName("shared"), "session plugin overrides agent/container");
        check(pipeline.registry().pluginOfName("agentOnly") != null, "agent plugin present");
        check(pipeline.registry().pluginOfName("containerOnly") != null, "container plugin present");
        check(pipeline.registry().pluginOfName("sessionOnly") != null, "session plugin present");
        check(pipeline.registry().pluginOfName("builtin:compress:default") != null, "builtin plugin present");

        // 容器插件解析
        ListableNamingContext naming = new ListableNamingContext();
        NamedPlugin beanPlugin = new NamedPlugin("bean-plugin", 1);
        naming.addBean(beanPlugin);
        ContextHitlRuntimeContext contextRuntime = new ContextHitlRuntimeContext(naming);
        check(contextRuntime.plugins().contains(beanPlugin), "ContextHitlRuntimeContext collects plugin beans");

        // DelegatingHitlRuntimeContext 合并父插件与追加插件
        DefaultHitlRuntimeContext parent = new DefaultHitlRuntimeContext();
        NamedPlugin parentShared = new NamedPlugin("shared", 1);
        NamedPlugin parentOnly = new NamedPlugin("parentOnly", 1);
        parent.setPlugins(HitlPluginRegistry.of(parentShared, parentOnly));
        parent.setModel(new FakeModel());
        NamedPlugin delegatedShared = new NamedPlugin("shared", 1);
        NamedPlugin delegatedExtra = new NamedPlugin("delegatedExtra", 1);
        DelegatingHitlRuntimeContext delegating = new DelegatingHitlRuntimeContext(parent);
        delegating.withPlugins(delegatedShared, delegatedExtra);

        HitlAgent agent2 = new HitlAgent();
        agent2.setRuntimeContext(parent);
        HitlAgentSession session2 = agent2.createSession(new HitlRequest(), ctx);
        session2.setRuntimeContext(delegating);
        session2.setPluginPipelineDirty(true);
        HitlPipeline pipeline2 = agent2.resolvePipeline(session2);
        same(delegatedShared, pipeline2.registry().pluginOfName("shared"), "delegating plugin overrides parent");
        check(pipeline2.registry().pluginOfName("parentOnly") != null, "parent plugin preserved");
        check(pipeline2.registry().pluginOfName("delegatedExtra") != null, "delegating extra plugin present");
        pass();
    }

    private static void testFailFastAndFailOpen() {
        // fail-fast 变换类插件：进入 error 状态
        HitlAgent agent = newAgent(new FakeModel("ok"), null);
        agent.plugins(new PromptContributor() {
            @Override
            public String name() {
                return "fail:closed";
            }

            @Override
            public int order() {
                return 1;
            }

            @Override
            public List<PromptSection> contribute(HitlTurnContext ctx) {
                throw new IllegalStateException("closed boom");
            }
        });
        HitlAgentContext ctx = baseContext();
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        List<HitlAgentEvent> events = new ArrayList<>();
        session.onEvent(events::add);
        agent.append(session, new HitlRequest().user("hello"));
        eq(HitlAgentSession.RunStatus.error, session.getRunStatus(), "fail-fast error status");
        check(session.getErrorMessage() != null && session.getErrorMessage().contains("closed boom"), "error message detail");
        check(!eventsOfType(events, HitlAgentEventType.ECHO_ERROR).isEmpty(), "fail-fast emits echo_error");

        // failOpen 变换类插件：降级忽略继续运行
        HitlAgent agent2 = newAgent(new FakeModel("safe"), null);
        agent2.plugins(new PromptContributor() {
            @Override
            public String name() {
                return "fail:open";
            }

            @Override
            public int order() {
                return 1;
            }

            @Override
            public boolean failOpen() {
                return true;
            }

            @Override
            public List<PromptSection> contribute(HitlTurnContext ctx) {
                throw new IllegalStateException("open boom");
            }
        });
        HitlAgentSession session2 = agent2.createSession(new HitlRequest(), ctx);
        List<HitlAgentEvent> events2 = new ArrayList<>();
        session2.onEvent(events2::add);
        agent2.append(session2, new HitlRequest().user("hello"));
        eq(HitlAgentSession.RunStatus.finish, session2.getRunStatus(), "failOpen continues finish");
        eq("safe", textOf(session2.last()), "failOpen model response");
        pass();
    }
}
