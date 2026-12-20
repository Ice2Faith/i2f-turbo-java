package i2f.ai.std.agent.hitl.plugin.approval;

import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;

/**
 * 工具调用审批策略插件（决策类）
 * <p>
 * 决定工具调用是否需要人工审批；多个策略依次询问，任意策略返回 true 即需要审批（只能收紧，不能放宽）。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 工具调用审批策略插件
 */
public interface ApprovalPolicy extends HitlAgentPlugin {

    /**
     * 判定某次工具调用是否需要审批
     *
     * @param ctx  本轮推理上下文
     * @param call 工具调用请求
     * @param def  工具定义，可能为 null
     * @return true 表示需要人工审批
     */
    boolean needApproval(HitlTurnContext ctx, ToolCallRequest call, ToolDefinition def);
}
