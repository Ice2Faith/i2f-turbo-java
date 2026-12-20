package i2f.ai.std.agent.hitl.internal;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.plugin.HitlPipeline;
import i2f.ai.std.agent.hitl.plugin.HitlPluginSupport;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.approval.ApprovalPolicy;
import i2f.ai.std.agent.hitl.plugin.model.ModelCallAround;
import i2f.ai.std.agent.hitl.plugin.model.ModelCallChain;
import i2f.ai.std.agent.hitl.plugin.model.ModelCallHook;
import i2f.ai.std.agent.hitl.plugin.tool.ToolCallAround;
import i2f.ai.std.agent.hitl.plugin.tool.ToolCallChain;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.ToolManagerContract;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 插件调用与审批协作组件
 * <p>
 * 负责模型调用阶段（路由 / 调用前改写 / 环绕链 / 流式分片观察 / 调用后归约）、
 * 工具调用环绕链与工具审批策略判定。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 模型与工具调用插件编排
 */
public class HitlPluginInvoker {

    protected final HitlAgent agent;

    public HitlPluginInvoker(HitlAgent agent) {
        this.agent = agent;
    }

    /**
     * 模型调用阶段：resolveModel 路由 → beforeModel 改写 → 回显请求载荷与进度 →
     * ModelCallAround 链（终点为内置调用，流式分片回调 onChunk）→ afterModel 归约
     */
    public AssistantMessage invokeModelWithPlugins(HitlAgentSession session, HitlTurnContext turn, AiRequest modelReq) {
        HitlAgentContext ctx = turn.getAgentContext() == null ? session.getContext() : turn.getAgentContext();
        HitlPipeline pipeline = turn.getPipeline();
        if (pipeline == null) {
            pipeline = agent.resolvePipeline(session);
            turn.setPipeline(pipeline);
        }
        if (turn.getModelReq() == null) {
            turn.setModelReq(modelReq);
        }

        // 1. 模型路由
        AiModel model = resolveModel(session, turn, pipeline, agent.resolveRuntime(session).model());
        if (model == null) {
            throw new IllegalStateException("model is null, please set model!");
        }

        // 2. 调用前改写
        AiRequest req = applyBeforeModel(session, turn, pipeline, turn.getModelReq());

        // 3. 回显请求载荷（beforeModel 之后、实际调用之前）与推理进度
        if (ctx != null && ctx.isEnableEchoRequestPayload()) {
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_REQUEST_PAYLOAD, req);
        }
        HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_PROGRESS, "模型推理中...");

        // 4. around 责任链（索引 0 为最外层）
        List<ModelCallHook> enabledHooks = collectEnabledHooks(session, pipeline);
        final Consumer<AssistantMessageChunk> chunkListener = chunk -> {
            for (ModelCallHook hook : enabledHooks) {
                try {
                    hook.onChunk(turn, chunk);
                } catch (Throwable e) {
                    HitlPluginSupport.isolateError(session, "onChunk", hook, e);
                }
            }
        };
        List<ModelCallAround> arounds = collectEnabledModelArounds(session, pipeline);
        ModelCallChain chain = buildModelCallChain(session, turn, model, chunkListener, arounds, 0);
        AssistantMessage resp = invokeModelChain(chain, req);
        if (resp == null) {
            throw new IllegalStateException("model generate result is null!");
        }
        // 读取实际生效请求（环绕链可能已替换 modelReq）
        AiRequest calledReq = turn.getModelReq() == null ? req : turn.getModelReq();

        // 5. 调用后处理
        resp = applyAfterModel(session, turn, enabledHooks, calledReq, resp);
        if (resp == null) {
            throw new IllegalStateException("model generate result is null!");
        }
        return resp;
    }

    /**
     * 模型路由：按序询问启用的 ModelCallHook.resolveModel，非 null 结果覆盖当前模型
     */
    protected AiModel resolveModel(HitlAgentSession session, HitlTurnContext turn,
                                   HitlPipeline pipeline, AiModel model) {
        for (ModelCallHook hook : pipeline.modelCallHooks()) {
            if (!HitlPluginSupport.isEnabled(hook, session)) {
                continue;
            }
            try {
                AiModel routed = hook.resolveModel(turn, model);
                if (routed != null) {
                    model = routed;
                }
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("resolveModel", hook, e);
            }
        }
        return model;
    }

    /**
     * 模型调用前改写：按序询问启用的 ModelCallHook.beforeModel，非 null 结果覆盖当前请求
     */
    protected AiRequest applyBeforeModel(HitlAgentSession session, HitlTurnContext turn,
                                         HitlPipeline pipeline, AiRequest req) {
        for (ModelCallHook hook : pipeline.modelCallHooks()) {
            if (!HitlPluginSupport.isEnabled(hook, session)) {
                continue;
            }
            try {
                AiRequest changed = hook.beforeModel(turn, req);
                if (changed != null) {
                    req = changed;
                    turn.setModelReq(req);
                }
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("beforeModel", hook, e);
            }
        }
        turn.setModelReq(req);
        return req;
    }

    /**
     * 收集启用的模型调用钩子（供流式分片观察与调用后归约复用）
     */
    protected List<ModelCallHook> collectEnabledHooks(HitlAgentSession session, HitlPipeline pipeline) {
        List<ModelCallHook> hooks = new ArrayList<>();
        for (ModelCallHook hook : pipeline.modelCallHooks()) {
            if (HitlPluginSupport.isEnabled(hook, session)) {
                hooks.add(hook);
            }
        }
        return hooks;
    }

    /**
     * 收集启用的模型调用环绕插件
     */
    protected List<ModelCallAround> collectEnabledModelArounds(HitlAgentSession session, HitlPipeline pipeline) {
        List<ModelCallAround> arounds = new ArrayList<>();
        for (ModelCallAround around : pipeline.modelCallArounds()) {
            if (HitlPluginSupport.isEnabled(around, session)) {
                arounds.add(around);
            }
        }
        return arounds;
    }

    /**
     * 执行模型调用责任链，统一转换检查型异常
     */
    protected AssistantMessage invokeModelChain(ModelCallChain chain, AiRequest req) {
        try {
            return chain.proceed(req);
        } catch (Throwable e) {
            if (e instanceof Error) {
                throw (Error) e;
            }
            if (e instanceof RuntimeException) {
                throw (RuntimeException) e;
            }
            throw new IllegalStateException("model invoke error: " + e.getMessage(), e);
        }
    }

    /**
     * 模型调用后归约：按序询问启用的 ModelCallHook.afterModel，非 null 结果覆盖当前响应
     */
    protected AssistantMessage applyAfterModel(HitlAgentSession session, HitlTurnContext turn,
                                               List<ModelCallHook> enabledHooks, AiRequest calledReq,
                                               AssistantMessage resp) {
        for (ModelCallHook hook : enabledHooks) {
            try {
                AssistantMessage changed = hook.afterModel(turn, calledReq, resp);
                if (changed != null) {
                    resp = changed;
                }
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("afterModel", hook, e);
            }
        }
        return resp;
    }

    /**
     * 构建模型调用责任链：索引 0 为最外层，末端为内置模型调用
     */
    protected ModelCallChain buildModelCallChain(final HitlAgentSession session, final HitlTurnContext turn,
                                                 final AiModel model,
                                                 final Consumer<AssistantMessageChunk> chunkListener,
                                                 final List<ModelCallAround> arounds, final int index) {
        if (arounds == null || index >= arounds.size()) {
            return req -> {
                turn.setModelReq(req);
                return new HitlModelInvoker(agent).invoke(session, model, req, chunkListener);
            };
        }
        final ModelCallAround current = arounds.get(index);
        return req -> current.invoke(turn, req,
                buildModelCallChain(session, turn, model, chunkListener, arounds, index + 1));
    }

    /**
     * 工具调用环绕入口：按管线中的 ToolCallAround 链包裹 ToolManager.callTool
     */
    public Object invokeToolCallAround(HitlAgentSession session, HitlTurnContext turn,
                                       ToolBaseCallRequest request, ToolManagerContract manager) throws Throwable {
        if (turn == null) {
            turn = agent.createTurnContext(session);
        }
        HitlPipeline pipeline = turn.getPipeline();
        if (pipeline == null) {
            pipeline = agent.resolvePipeline(session);
            turn.setPipeline(pipeline);
        }
        List<ToolCallAround> arounds = new ArrayList<>();
        for (ToolCallAround around : pipeline.toolCallArounds()) {
            if (HitlPluginSupport.isEnabled(around, session)) {
                arounds.add(around);
            }
        }
        ToolCallChain chain = buildToolCallChain(session, turn, manager, arounds, 0);
        return chain.proceed(request);
    }

    /**
     * 构建工具调用责任链：索引 0 为最外层，末端为 manager.callTool(request)
     */
    protected ToolCallChain buildToolCallChain(final HitlAgentSession session, final HitlTurnContext turn,
                                               final ToolManagerContract manager,
                                               final List<ToolCallAround> arounds, final int index) {
        if (arounds == null || index >= arounds.size()) {
            return req -> manager.callTool(req);
        }
        final ToolCallAround current = arounds.get(index);
        return req -> current.callTool(turn, req, manager,
                buildToolCallChain(session, turn, manager, arounds, index + 1));
    }

    /**
     * 工具调用审批判定：按插件管线中启用的 ApprovalPolicy 依次询问（任意 true 即需审批），
     * 预置全量审批表（需审批 reject=true，无需审批 reject=false），返回本轮是否暂停等待审批
     */
    public boolean onToolCallsApproval(List<ToolCallRequest> toolCalls, HitlAgentSession session, HitlTurnContext turn) {
        HitlAgentContext ctx = session.getContext();
        session.setToolCallApprovalList(new ArrayList<>());

        HitlPipeline pipeline = turn == null ? null : turn.getPipeline();
        if (pipeline == null) {
            pipeline = agent.resolvePipeline(session);
        }

        Map<String, ToolDefinition> tools = new HashMap<>();
        ToolManager toolManager = agent.resolveRuntime(session).toolManager();
        if (toolManager != null) {
            List<ToolDefinition> list = toolManager.listTools();
            if (list != null) {
                for (ToolDefinition def : list) {
                    if (def != null) {
                        tools.put(def.getName(), def);
                    }
                }
            }
        }

        boolean requireApproval = false;
        for (ToolCallRequest toolCall : toolCalls) {
            if (toolCall == null) {
                continue;
            }
            ToolDefinition def = tools.get(toolCall.getName());
            boolean needApproval = needToolCallApproval(turn, pipeline, ctx, toolCall, def);
            if (needApproval) {
                requireApproval = true;
            }
            HitlToolCallApproval approval = new HitlToolCallApproval();
            approval.setId(toolCall.getId());
            approval.setReject(needApproval); // 需要审批，默认就拒绝
            approval.setRejectReason(null);
            session.getToolCallApprovalList().add(approval);
        }
        return requireApproval;
    }

    /**
     * 单次工具调用审批判定：优先使用管线中的 ApprovalPolicy 链（任意 true 即需要审批）；
     * 管线中不存在任何审批策略时回退控制面策略，保持旧行为
     */
    protected boolean needToolCallApproval(HitlTurnContext turn, HitlPipeline pipeline,
                                           HitlAgentContext ctx, ToolCallRequest toolCall, ToolDefinition def) {
        List<ApprovalPolicy> policies = pipeline == null ? null : pipeline.approvalPolicies();
        if (policies == null || policies.isEmpty()) {
            HitlToolCallApprovalStrategy strategy = ctx == null ? null : ctx.getToolCallApprovalStrategy();
            if (strategy == null) {
                strategy = HitlAgent.DEFAULT_TOOL_CALL_APPROVAL_STRATEGY;
            }
            return strategy.needApproval(toolCall, def, ctx);
        }
        HitlAgentSession session = turn == null ? null : turn.getSession();
        for (ApprovalPolicy policy : policies) {
            if (!HitlPluginSupport.isEnabled(policy, session)) {
                continue;
            }
            boolean need;
            try {
                need = policy.needApproval(turn, toolCall, def);
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("needApproval", policy, e);
                continue;
            }
            if (need) {
                return true;
            }
        }
        return false;
    }
}
