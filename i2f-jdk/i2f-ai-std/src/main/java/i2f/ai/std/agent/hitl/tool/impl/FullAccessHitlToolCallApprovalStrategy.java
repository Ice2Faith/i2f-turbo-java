package i2f.ai.std.agent.hitl.tool.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;

/**
 * 全部放行的工具审批策略
 * <p>
 * 任何工具调用都无需审批，适用于完全信任执行环境或全自动场景。
 *
 * @author Ice2Faith
 * @date 2026/12/11 10:12
 * @desc 全部放行的审批策略
 */
public class FullAccessHitlToolCallApprovalStrategy implements HitlToolCallApprovalStrategy {
    @Override
    public boolean needApproval(ToolCallRequest call, ToolDefinition def, HitlAgentContext ctx) {
        return false;
    }
}
