package i2f.ai.std.agent.hitl.tool;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;

/**
 * HitlAgent 工具调用审批策略
 * <p>
 * 在工具调用前决定是否需要暂停等待人工审批；默认策略为
 * {@link i2f.ai.std.agent.hitl.tool.impl.AnyTagAllowHitlToolCallApprovalStrategy}，
 * 允许标签包含 {@code auto}（{@code AiTags.AUTO_VALUE}）的工具自动放行。
 *
 * @author Ice2Faith
 * @date 2026/12/11 10:02
 * @desc 工具调用审批策略接口
 */
public interface HitlToolCallApprovalStrategy {
    /**
     * 判定某次工具调用是否需要审批
     *
     * @param call 工具调用请求
     * @param def  工具定义，可能为 null（工具未暴露或未找到定义时由策略决定，默认策略视为需要审批）
     * @param ctx  控制面配置
     * @return true 表示需要人工审批（暂停在 approval 状态），false 表示自动放行
     */
    boolean needApproval(ToolCallRequest call, ToolDefinition def, HitlAgentContext ctx);
}
