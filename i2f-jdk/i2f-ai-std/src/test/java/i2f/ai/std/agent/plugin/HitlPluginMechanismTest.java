package i2f.ai.std.agent.plugin;

import i2f.ai.std.agent.HitlAgent;
import i2f.ai.std.agent.HitlAgentContext;
import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.agent.HitlRequest;
import i2f.ai.std.agent.event.HitlAgentEvent;
import i2f.ai.std.agent.event.HitlAgentEventType;
import i2f.ai.std.agent.internal.HitlDelegateCallSupport;
import i2f.ai.std.agent.internal.HitlPluginCoordinator;
import i2f.ai.std.agent.plugin.model.ModelCallAround;
import i2f.ai.std.agent.plugin.model.ModelCallChain;
import i2f.ai.std.agent.plugin.model.ModelCallHook;
import i2f.ai.std.agent.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.plugin.prompt.PromptSection;
import i2f.ai.std.agent.plugin.prompt.StdPromptSlot;
import i2f.ai.std.agent.plugin.registry.ContextHitlPluginRegistry;
import i2f.ai.std.agent.plugin.registry.UnmodifiableHitlPluginRegistry;
import i2f.ai.std.agent.plugin.tool.ToolContributor;
import i2f.ai.std.agent.plugin.tool.ToolFilter;
import i2f.ai.std.agent.tool.HitlToolCallInterceptor;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.stream.StreamAiModel;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManagerContract;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.context.impl.ListableNamingContext;
import i2f.reference.Reference;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static i2f.ai.std.agent.plugin.HitlPluginTestSupport.*;

/**
 * HitlAgent 插件机制单元测试（plain main 风格，无网络依赖）
 * <p>
 * 使用假 {@link AiModel} 与假 {@link i2f.ai.std.tool.ToolManager} 覆盖：
 * 注册表合并/覆盖/排序、管线快照、提示词槽位装配与事件、
 * 模型钩子与 around 链（含流式 onChunk）、工具过滤与保护名单、
 * 工具调用 around 与旧拦截器最内层顺序；消息阶段、压缩、审批、编解码与异常分级见
 * {@link HitlPluginMessageMechanismTest}。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 插件机制单元测试
 */
public class HitlPluginMechanismTest {

    private static java.util.concurrent.atomic.AtomicReference<List<String>> traceFilterInput;
    private static java.util.concurrent.atomic.AtomicReference<List<String>> traceFilter3Input;

    public static void main(String[] args) throws Throwable {
        testRegistryMergeAndOrder();
        testContextPluginRegistry();
        testPipelineSnapshotAndBuiltins();
        testPromptSlotOrderAndEvents();
        testModelHooksRouteAndReduce();
        testStreamOnChunkAndIsolation();
        testModelAroundChain();
        testModelAroundShortCircuit();
        testModelAroundRetry();
        testToolFilterChainAndProtection();
        testToolCallAroundOrderAndLegacyAdapter();
        HitlPluginMessageMechanismTest.runAll();
        System.out.println("ALL PASS: " + passed + " assertions groups");
        System.out.println("HitlPluginMechanismTest PASS");
    }

    // ///////////////////////////////////////////////
    // 用例

    private static void testRegistryMergeAndOrder() {
        NamedPlugin a = new NamedPlugin("a", 10);
        NamedPlugin b = new NamedPlugin("b", 5);
        NamedPlugin c = new NamedPlugin("c", 5);
        NamedPlugin b2 = new NamedPlugin("b", 20);

        UnmodifiableHitlPluginRegistry r1 = HitlPluginRegistry.of(a, b);
        List<HitlAgentPlugin> list1 = r1.plugins();
        eq(2, list1.size(), "registry size");
        same(b, list1.get(0), "stable order asc first");
        same(a, list1.get(1), "stable order asc second");

        UnmodifiableHitlPluginRegistry merged = HitlPluginRegistry.merge(r1, HitlPluginRegistry.of(c, b2));
        List<HitlAgentPlugin> mergedList = merged.plugins();
        eq(3, mergedList.size(), "merged size");
        same(c, mergedList.get(0), "merged order 0");
        same(a, mergedList.get(1), "merged order 1");
        same(b2, mergedList.get(2), "merged order 2");
        same(b2, merged.pluginOfName("b"), "same name override");
        same(c, merged.pluginOfName("c"), "lookup by name");
        check(merged.contains(b2), "contains plugin");
        check(!merged.contains(b), "overridden plugin removed");

        check(HitlPluginRegistry.merge().isEmpty(), "merge empty");
        check(HitlPluginRegistry.of((HitlAgentPlugin[]) null).isEmpty(), "of null empty");
        check(HitlPluginRegistry.of(new HitlAgentPlugin[0]).isEmpty(), "of empty");
        pass();
    }

    private static void testContextPluginRegistry() {
        // 默认构造：空容器不抛异常
        ContextHitlPluginRegistry empty = new ContextHitlPluginRegistry();
        check(empty.isEmpty(), "default context registry empty");
        check(new ContextHitlPluginRegistry(null).isEmpty(), "null context registry empty");

        // 容器动态注册表：每次 plugins() 查询容器最新内容并稳定排序
        ListableNamingContext naming = new ListableNamingContext();
        HitlPluginRegistry registry = HitlPluginRegistry.of(naming);
        check(registry.isEmpty(), "context registry empty initially");

        NamedPlugin p1 = new NamedPlugin("ctx-1", 20);
        NamedPlugin p2 = new NamedPlugin("ctx-2", 10);
        naming.addBean("ctx-1-bean", p1);
        naming.addBean("ctx-2-bean", p2);
        List<HitlAgentPlugin> plugins = registry.plugins();
        eq(2, plugins.size(), "context registry dynamic grows");
        same(p2, plugins.get(0), "context registry sorted by order 0");
        same(p1, plugins.get(1), "context registry sorted by order 1");
        same(p1, registry.pluginOfName("ctx-1"), "context registry lookup by name");
        eq(2, registry.pluginsOf(NamedPlugin.class).size(), "context registry filter by type");

        // merge 时对动态注册表做快照，后续容器变化不影响快照
        UnmodifiableHitlPluginRegistry merged = HitlPluginRegistry.merge(registry);
        eq(2, merged.plugins().size(), "merge dynamic registry snapshot size");
        naming.addBean("ctx-3-bean", new NamedPlugin("ctx-3", 30));
        eq(2, merged.plugins().size(), "merge result remains snapshot");
        eq(3, registry.plugins().size(), "context registry sees new bean");
        pass();
    }

    private static void testPipelineSnapshotAndBuiltins() {
        HitlAgent agent = newAgent(new FakeModel(), null);
        HitlAgentContext ctx = baseContext();
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        HitlPipeline pipeline = agent.resolvePipeline(session);

        check(pipeline.registry().pluginOfName("builtin:prompt:dynamic-tool-loader") != null, "builtin dynamic prompt");
        check(pipeline.registry().pluginOfName("builtin:prompt:skill-list") != null, "builtin skill prompt");
        check(pipeline.registry().pluginOfName("builtin:prompt:skill-recommend") != null, "builtin skill recommend");
        check(pipeline.registry().pluginOfName("builtin:prompt:positive-rag") != null, "builtin rag prompt");
        check(pipeline.registry().pluginOfName("builtin:tool:lru-filter") != null, "builtin lru filter");
        check(pipeline.registry().pluginOfName("builtin:compress:default") != null, "builtin compress policy");
        check(pipeline.registry().pluginOfName("adapter:approval-strategy") != null, "legacy approval adapter");
        check(pipeline.registry().pluginOfName("adapter:prompt-injector") != null, "legacy prompt adapter");
        check(pipeline.registry().pluginOfName("adapter:tool-call-interceptor") != null, "legacy interceptor adapter");

        eq(5, pipeline.promptContributors().size(), "pipeline prompt contributors");
        eq(1, pipeline.toolFilters().size(), "pipeline tool filters");
        eq(1, pipeline.historyCompressPolicies().size(), "pipeline compress policies");
        eq(1, pipeline.approvalPolicies().size(), "pipeline approval policies");
        eq(1, pipeline.toolCallArounds().size(), "pipeline tool call arounds");
        eq(0, pipeline.modelCallHooks().size(), "pipeline model hooks");
        eq(0, pipeline.messageCodecs().size(), "pipeline message codecs");
        check(new HitlPipeline(null).plugins().isEmpty(), "null pipeline safe");
        pass();
    }

    private static void testPromptSlotOrderAndEvents() {
        HitlAgent agent = newAgent(new FakeModel(), null);
        PromptContributor c1 = new PromptContributor() {
            @Override
            public String name() {
                return "prompt:c1";
            }

            @Override
            public int order() {
                return 10;
            }

            @Override
            public List<PromptSection> contribute(HitlTurnContext ctx) {
                return Arrays.asList(
                        PromptSection.of(StdPromptSlot.DYNAMIC_TURN, 2, "dyn-2", HitlAgentEventType.ECHO_SYSTEM_INJECT),
                        PromptSection.of(StdPromptSlot.STABLE_SYSTEM, 0, "stable-0", HitlAgentEventType.ECHO_SYSTEM_INJECT),
                        PromptSection.of(StdPromptSlot.DYNAMIC_TURN, 5, "   ", HitlAgentEventType.ECHO_SYSTEM_INJECT),
                        null
                );
            }
        };
        PromptContributor c2 = new PromptContributor() {
            @Override
            public String name() {
                return "prompt:c2";
            }

            @Override
            public int order() {
                return 5;
            }

            @Override
            public List<PromptSection> contribute(HitlTurnContext ctx) {
                return Arrays.asList(
                        PromptSection.of(StdPromptSlot.DYNAMIC_TURN, 1, "dyn-1", HitlAgentEventType.ECHO_DYNAMIC_TOOL),
                        PromptSection.of(StdPromptSlot.RAG_POSITIVE, 0, "rag-0", HitlAgentEventType.ECHO_SKILL)
                );
            }
        };
        agent.plugins(c1, c2);

        HitlAgentContext ctx = baseContext();
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        List<HitlAgentEvent> events = new ArrayList<>();
        session.onEvent(events::add);

        AiRequest req = new AiRequest();
        req.setMessageList(new ArrayList<AiMessage>(Collections.<AiMessage>singletonList(new UserMessage("hello"))));
        agent.injectContext(session, req);

        List<AiMessage> msgs = req.getMessageList();
        eq(2, msgs.size(), "prefix(stable only) + original message count");
        eq("stable-0", msgs.get(0).text(), "slot STABLE_SYSTEM first");
        eq("hello", msgs.get(1).text(), "original message kept at tail");

        eq(4, events.size(), "blank sections filtered");
        eq(HitlAgentEventType.ECHO_SYSTEM_INJECT, events.get(0).getType(), "event 0 type");
        eq("stable-0", eventMessageText(events.get(0)), "event 0 text");
        eq(HitlAgentEventType.ECHO_SKILL, events.get(1).getType(), "event 1 type");
        eq("rag-0", eventMessageText(events.get(1)), "event 1 text");
        eq(HitlAgentEventType.ECHO_DYNAMIC_TOOL, events.get(2).getType(), "event 2 type");
        eq("dyn-1", eventMessageText(events.get(2)), "event 2 text");
        eq(HitlAgentEventType.ECHO_SYSTEM_INJECT, events.get(3).getType(), "event 3 type");
        eq("dyn-2", eventMessageText(events.get(3)), "event 3 text");

        // 动态槽位（RAG_POSITIVE / DYNAMIC_TURN）不进入消息前缀，被分流收集到 turn extensions（供 rewrite 尾消息使用）
        HitlTurnContext verifyTurn = agent.createTurnContext(session);
        verifyTurn.setModelReq(req);
        new HitlPluginCoordinator(agent).applyPromptContributors(session, verifyTurn);
        List<String> dynamicSections = HitlDelegateCallSupport.collectDynamicSystemSections(verifyTurn);
        eq(Arrays.asList("rag-0", "dyn-1", "dyn-2"), dynamicSections, "dynamic sections collected in slot order");
        pass();
    }

    private static void testModelHooksRouteAndReduce() {
        FakeModel origin = new FakeModel("origin");
        FakeModel routed = new FakeModel("routed");
        List<String> trace = new ArrayList<>();

        HitlAgent agent = newAgent(origin, null);
        agent.plugins(
                new ModelCallHook() {
                    @Override
                    public String name() {
                        return "hook:1";
                    }

                    @Override
                    public int order() {
                        return 1;
                    }

                    @Override
                    public AiModel resolveModel(HitlTurnContext ctx, AiModel originModel) {
                        trace.add("resolve1");
                        return routed;
                    }

                    @Override
                    public AiRequest beforeModel(HitlTurnContext ctx, AiRequest req) {
                        trace.add("before1");
                        req.getMessageList().add(new SystemMessage("before-marker"));
                        return req;
                    }

                    @Override
                    public AssistantMessage afterModel(HitlTurnContext ctx, AiRequest req, AssistantMessage resp) {
                        trace.add("after1");
                        resp.setText(resp.getText() + "-after1");
                        return resp;
                    }
                },
                new ModelCallHook() {
                    @Override
                    public String name() {
                        return "hook:2";
                    }

                    @Override
                    public int order() {
                        return 2;
                    }

                    @Override
                    public AiModel resolveModel(HitlTurnContext ctx, AiModel originModel) {
                        trace.add("resolve2");
                        return originModel;
                    }

                    @Override
                    public AiRequest beforeModel(HitlTurnContext ctx, AiRequest req) {
                        trace.add("before2");
                        return req;
                    }

                    @Override
                    public AssistantMessage afterModel(HitlTurnContext ctx, AiRequest req, AssistantMessage resp) {
                        trace.add("after2");
                        resp.setText(resp.getText() + "-after2");
                        return resp;
                    }
                }
        );

        HitlAgentContext ctx = baseContext();
        ctx.setEnableEchoRequestPayload(true);
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        List<HitlAgentEvent> events = new ArrayList<>();
        session.onEvent(events::add);
        agent.append(session, new HitlRequest().user("hello"));

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "run finish");
        eq(0, origin.requests.size(), "origin model not called");
        eq(1, routed.requests.size(), "routed model called once");
        eq(Arrays.asList("resolve1", "resolve2", "before1", "before2", "after1", "after2"), trace, "hook trace");
        check(containsMessageText(routed.requests.get(0), "before-marker"), "beforeModel rewrite reaches model");
        eq("routed-after1-after2", textOf(session.last()), "afterModel reduce result");

        List<HitlAgentEvent> payloadEvents = eventsOfType(events, HitlAgentEventType.ECHO_REQUEST_PAYLOAD);
        eq(1, payloadEvents.size(), "request payload event emitted");
        check(payloadEvents.get(0).getData() instanceof AiRequest, "payload data is AiRequest");
        check(containsMessageText((AiRequest) payloadEvents.get(0).getData(), "before-marker"),
                "payload emitted after beforeModel");
        pass();
    }

    private static void testStreamOnChunkAndIsolation() {
        List<AssistantMessageChunk> seen = new ArrayList<>();
        StreamAiModel streamModel = new StreamAiModel() {
            @Override
            public void stream(AiRequest request, Consumer<Reference<AssistantMessageChunk>> consumer) {
                AssistantMessageChunk c1 = new AssistantMessageChunk();
                c1.setText("hel");
                consumer.accept(Reference.of(c1));
                AssistantMessageChunk c2 = new AssistantMessageChunk();
                c2.setText("lo");
                consumer.accept(Reference.of(c2));
                consumer.accept(Reference.<AssistantMessageChunk>finish());
            }
        };
        HitlAgent agent = newAgent(streamModel, null);
        agent.plugins(
                new ModelCallHook() {
                    @Override
                    public String name() {
                        return "hook:chunk-recorder";
                    }

                    @Override
                    public int order() {
                        return 1;
                    }

                    @Override
                    public void onChunk(HitlTurnContext ctx, AssistantMessageChunk chunk) {
                        seen.add(chunk);
                    }
                },
                new ModelCallHook() {
                    @Override
                    public String name() {
                        return "hook:chunk-thrower";
                    }

                    @Override
                    public int order() {
                        return 2;
                    }

                    @Override
                    public void onChunk(HitlTurnContext ctx, AssistantMessageChunk chunk) {
                        throw new IllegalStateException("chunk boom");
                    }
                }
        );
        HitlAgentContext ctx = baseContext();
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        List<HitlAgentEvent> events = new ArrayList<>();
        session.onEvent(events::add);
        agent.append(session, new HitlRequest().user("hello"));

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "stream run finish");
        eq("hello", textOf(session.last()), "merged stream response");
        eq(2, seen.size(), "onChunk invoked per value chunk");
        eq("hel", seen.get(0).getText(), "chunk 0");
        eq("lo", seen.get(1).getText(), "chunk 1");
        eq(2, eventsOfType(events, HitlAgentEventType.ECHO_ASSISTANT_DELTA).size(), "delta events");
        check(!eventsOfType(events, HitlAgentEventType.ECHO_ERROR).isEmpty(), "chunk hook error isolated");
        pass();
    }

    private static void testModelAroundChain() {
        List<String> trace = new ArrayList<>();
        FakeModel model = new FakeModel(trace).script(new AssistantMessage("ok", AssistantMessage.FinishReason.STOP));
        HitlAgent agent = newAgent(model, null);
        agent.plugins(around("A", 10, trace), around("B", 20, trace));
        HitlAgentContext ctx = baseContext();
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        agent.append(session, new HitlRequest().user("hello"));

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "around run finish");
        eq("ok", textOf(session.last()), "around response");
        eq(Arrays.asList("A:in", "B:in", "model", "B:out", "A:out"), trace, "around order");
        pass();
    }

    private static void testModelAroundShortCircuit() {
        FakeModel model = new FakeModel("should-not-call");
        HitlAgent agent = newAgent(model, null);
        agent.plugins(new ModelCallAround() {
            @Override
            public String name() {
                return "around:short";
            }

            @Override
            public int order() {
                return 10;
            }

            @Override
            public AssistantMessage invoke(HitlTurnContext ctx, AiRequest req, ModelCallChain next) {
                return new AssistantMessage("shortcut", AssistantMessage.FinishReason.STOP);
            }
        });
        HitlAgentContext ctx = baseContext();
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        agent.append(session, new HitlRequest().user("hello"));

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "shortcut run finish");
        eq(0, model.requests.size(), "shortcut bypasses model");
        eq("shortcut", textOf(session.last()), "shortcut response");
        pass();
    }

    private static void testModelAroundRetry() {
        final int[] calls = new int[]{0};
        AiModel flaky = new AiModel() {
            @Override
            public AssistantMessage generate(AiRequest req) {
                calls[0]++;
                if (calls[0] == 1) {
                    throw new IllegalStateException("boom");
                }
                return new AssistantMessage("retry-ok", AssistantMessage.FinishReason.STOP);
            }
        };
        HitlAgent agent = newAgent(flaky, null);
        agent.plugins(new ModelCallAround() {
            private int attempts = 0;

            @Override
            public String name() {
                return "around:retry";
            }

            @Override
            public int order() {
                return 10;
            }

            @Override
            public AssistantMessage invoke(HitlTurnContext ctx, AiRequest req, ModelCallChain next) throws Throwable {
                attempts++;
                try {
                    return next.proceed(req);
                } catch (RuntimeException e) {
                    if (attempts < 2) {
                        return next.proceed(req);
                    }
                    throw e;
                }
            }
        });
        HitlAgentContext ctx = baseContext();
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        agent.append(session, new HitlRequest().user("hello"));

        eq(HitlAgentSession.RunStatus.finish, session.getRunStatus(), "retry run finish");
        eq(2, calls[0], "model retried");
        eq("retry-ok", textOf(session.last()), "retry response");
        pass();
    }

    private static void testToolFilterChainAndProtection() {
        FakeToolManager manager = new FakeToolManager(tool("normal1"), tool("normal2"));
        HitlAgent agent = newAgent(new FakeModel(), manager);
        agent.plugins(toolFilterPlugins());

        traceFilterInput = new java.util.concurrent.atomic.AtomicReference<List<String>>();
        traceFilter3Input = new java.util.concurrent.atomic.AtomicReference<List<String>>();

        HitlAgentContext ctx = baseContext();
        ctx.setEnableTools(true);
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        List<HitlAgentEvent> events = new ArrayList<>();
        session.onEvent(events::add);
        AiRequest req = new AiRequest();
        req.setMessageList(new ArrayList<AiMessage>(Collections.<AiMessage>singletonList(new UserMessage("hi"))));
        req.setToolList(new CopyOnWriteArrayList<ToolDefinition>());
        agent.injectContext(session, req);

        eq(Arrays.asList("normal1", "normal2", "contrib", "guard-tool"), traceFilterInput.get(), "filter1 input");
        eq(Arrays.asList("normal2", "contrib"), traceFilter3Input.get(), "null filter keeps previous result");
        eq(Arrays.asList("normal2", "guard-tool"), toolNames(req.getToolList()), "filtered + protected restored");

        List<HitlAgentEvent> toolEvents = eventsOfType(events, HitlAgentEventType.DEFINITION_TOOL);
        eq(2, toolEvents.size(), "definition tool event count");
        eq("normal2", ((ToolDefinition) toolEvents.get(0).getData()).getName(), "definition event 0");
        eq("guard-tool", ((ToolDefinition) toolEvents.get(1).getData()).getName(), "definition event 1");
        pass();
    }

    /**
     * 构造工具过滤测试插件：工具贡献者 + 三个过滤器（filter2 返回 null 保持前序结果）
     */
    private static HitlAgentPlugin[] toolFilterPlugins() {
        ToolContributor contributor = new ToolContributor() {
            @Override
            public String name() {
                return "tools:contributor";
            }

            @Override
            public int order() {
                return 10;
            }

            @Override
            public List<ToolDefinition> contributeTools(HitlTurnContext ctx) {
                return Arrays.asList(tool("contrib"), tool("guard-tool"));
            }
        };
        ToolFilter filter1 = new ToolFilter() {
            @Override
            public String name() {
                return "tools:filter1";
            }

            @Override
            public int order() {
                return 5;
            }

            @Override
            public List<ToolDefinition> filter(HitlTurnContext ctx, List<ToolDefinition> tools) {
                traceFilterInput.set(toolNames(tools));
                List<ToolDefinition> ret = new ArrayList<>();
                for (ToolDefinition tool : tools) {
                    if (!"normal1".equals(tool.getName()) && !"guard-tool".equals(tool.getName())) {
                        ret.add(tool);
                    }
                }
                return ret;
            }

            @Override
            public Set<String> protectedToolNames(HitlTurnContext ctx) {
                return Collections.singleton("guard-tool");
            }
        };
        ToolFilter filter2 = new ToolFilter() {
            @Override
            public String name() {
                return "tools:filter2";
            }

            @Override
            public int order() {
                return 6;
            }

            @Override
            public List<ToolDefinition> filter(HitlTurnContext ctx, List<ToolDefinition> tools) {
                return null;
            }
        };
        ToolFilter filter3 = new ToolFilter() {
            @Override
            public String name() {
                return "tools:filter3";
            }

            @Override
            public int order() {
                return 7;
            }

            @Override
            public List<ToolDefinition> filter(HitlTurnContext ctx, List<ToolDefinition> tools) {
                traceFilter3Input.set(toolNames(tools));
                List<ToolDefinition> ret = new ArrayList<>();
                for (ToolDefinition tool : tools) {
                    if ("normal2".equals(tool.getName())) {
                        ret.add(tool);
                    }
                }
                return ret;
            }
        };
        return new HitlAgentPlugin[]{contributor, filter1, filter2, filter3};
    }

    private static void testToolCallAroundOrderAndLegacyAdapter() throws Throwable {
        List<String> trace = new ArrayList<>();
        HitlAgentContext ctx = baseContext();
        ctx.setToolCallInterceptor(new HitlToolCallInterceptor() {
            @Override
            public Object callTool(ToolBaseCallRequest request, ToolManagerContract manager) throws Throwable {
                trace.add("legacy:in");
                try {
                    return manager.callTool(request);
                } finally {
                    trace.add("legacy:out");
                }
            }
        });
        HitlAgent agent = newAgent(new FakeModel(), null);
        agent.plugins(
                toolAround("A", 1, trace),
                toolAround("B", 2, trace),
                toolAround("C", 3, null)
        );
        HitlAgentSession session = agent.createSession(new HitlRequest(), ctx);
        FakeToolManager manager = new FakeToolManager(tool("tool"));
        ToolCallRequest request = call("call-1", "tool", "{}");

        Object ret = agent.invokeToolCallAround(session, null, request, manager);
        eq("tool-result:tool", ret, "tool call result");
        eq(Arrays.asList("A:in", "B:in", "legacy:in", "legacy:out", "B:out", "A:out"), trace,
                "tool around chain order with legacy innermost");
        eq(Collections.singletonList("tool"), manager.calls, "manager called once");

        // 旧拦截器短路：仍位于最内层，around 外层照常包裹
        List<String> trace2 = new ArrayList<>();
        ctx.setToolCallInterceptor(new HitlToolCallInterceptor() {
            @Override
            public Object callTool(ToolBaseCallRequest request, ToolManagerContract manager) {
                trace2.add("legacy:short");
                return "short-result";
            }
        });
        agent.plugins(
                toolAround("A", 1, trace2),
                toolAround("B", 2, trace2)
        );
        session.setPluginPipelineDirty(true);
        manager.calls.clear();
        Object ret2 = agent.invokeToolCallAround(session, null, request, manager);
        eq("short-result", ret2, "legacy interceptor short circuit result");
        eq(0, manager.calls.size(), "manager not called on legacy short circuit");
        eq(Arrays.asList("A:in", "B:in", "legacy:short", "B:out", "A:out"), trace2, "short circuit trace");
        pass();
    }
}
