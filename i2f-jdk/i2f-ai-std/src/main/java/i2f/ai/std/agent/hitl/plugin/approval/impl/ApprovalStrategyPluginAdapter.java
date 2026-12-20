package i2f.ai.std.agent.hitl.plugin.approval.impl;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.approval.ApprovalPolicy;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;

/**
 * 旧 API 适配器：控制面 {@link HitlToolCallApprovalStrategy} 转为 {@link ApprovalPolicy}
 * <p>
 * 始终启用，每次判定时动态读取 {@code ctx.getToolCallApprovalStrategy()}，
 * 未配置时回退默认策略 {@link HitlAgent#DEFAULT_TOOL_CALL_APPROVAL_STRATEGY}。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 工具调用审批策略适配插件
 */
public class ApprovalStrategyPluginAdapter implements ApprovalPolicy {
    public static final String PLUGIN_NAME = "adapter:approval-strategy";

    @Override
    public String name() {
        return PLUGIN_NAME;
    }

    @Override
    public int order() {
        return 0;
    }

    @Override
    public boolean needApproval(HitlTurnContext ctx, ToolCallRequest call, ToolDefinition def) {
        HitlAgentContext agentContext = ctx == null ? null : ctx.getAgentContext();
        HitlToolCallApprovalStrategy strategy = agentContext == null ? null : agentContext.getToolCallApprovalStrategy();
        if (strategy == null) {
            strategy = HitlAgent.DEFAULT_TOOL_CALL_APPROVAL_STRATEGY;
        }
        return strategy.needApproval(call, def, agentContext);
    }
}
