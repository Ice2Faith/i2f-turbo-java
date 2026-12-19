package i2f.ai.std.agent.hitl.tool.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 任意标签命中即放行的工具审批策略
 * <p>
 * 工具定义存在且至少命中一个允许标签时自动放行（不审批）；
 * 工具定义为 null、无标签或未命中任何允许标签时需要审批（fail-closed）。
 *
 * @author Ice2Faith
 * @date 2026/12/11 10:04
 * @desc 任意标签命中即放行的审批策略
 */
public class AnyTagAllowHitlToolCallApprovalStrategy implements HitlToolCallApprovalStrategy {
    /**
     * 允许自动放行的工具标签集合（线程安全）
     */
    protected CopyOnWriteArraySet<String> allowTags = new CopyOnWriteArraySet<>();

    /**
     * @param allowTags 允许自动放行的工具标签集合，不能为 null
     */
    public AnyTagAllowHitlToolCallApprovalStrategy(Collection<String> allowTags) {
        this.allowTags.addAll(allowTags);
    }

    @Override
    public boolean needApproval(ToolCallRequest call, ToolDefinition def, HitlAgentContext ctx) {
        if (def == null) {
            return true;
        }
        Set<String> tags = def.getTags();
        if (tags == null || tags.isEmpty()) {
            return true;
        }
        for (String allowTag : allowTags) {
            if (tags.contains(allowTag)) {
                return false;
            }
        }
        return true;
    }
}
