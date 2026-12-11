package i2f.ai.std.agent.hitl.tool;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;

/**
 * @author Ice2Faith
 * @date 2026/12/11 10:02
 * @desc
 */
public interface HitlToolCallApprovalStrategy {
    /**
     * @param call call request
     * @param def  maybe null
     * @param ctx  runtime context
     * @return
     */
    boolean needApproval(ToolCallRequest call, ToolDefinition def, HitlAgentContext ctx);
}
