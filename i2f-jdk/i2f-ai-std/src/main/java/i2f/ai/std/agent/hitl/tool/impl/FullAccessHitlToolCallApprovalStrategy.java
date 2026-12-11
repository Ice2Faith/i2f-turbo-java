package i2f.ai.std.agent.hitl.tool.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;

/**
 * @author Ice2Faith
 * @date 2026/12/11 10:12
 * @desc
 */
public class FullAccessHitlToolCallApprovalStrategy implements HitlToolCallApprovalStrategy {
    @Override
    public boolean needApproval(ToolCallRequest call, ToolDefinition def, HitlAgentContext ctx) {
        return false;
    }
}
