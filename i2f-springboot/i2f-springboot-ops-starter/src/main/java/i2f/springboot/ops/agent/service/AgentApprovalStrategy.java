package i2f.springboot.ops.agent.service;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Agent 工具调用审批策略
 * <p>
 * 对齐旧前端（assets/ops/open-ai/index.html）的审批判定语义：
 * <ol>
 *     <li>{@code enableFullAccess=true}：全部免审批</li>
 *     <li>工具定义 tags 包含 {@code auto} 且前端自动审批标签包含 {@code auto}：免审批</li>
 *     <li>工具定义 tags 非空且全部被前端自动审批标签包含：免审批</li>
 *     <li>其余情况（含工具定义不存在、tags 为空）：需要审批</li>
 * </ol>
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc 工具调用审批策略
 */
public class AgentApprovalStrategy implements HitlToolCallApprovalStrategy {

    /**
     * 全量放行开关
     */
    protected final boolean fullAccess;

    /**
     * 前端配置的自动审批工具标签集合（非空，不可变）
     */
    protected final Set<String> autoApprovalToolTags;

    public AgentApprovalStrategy(boolean fullAccess, Collection<String> autoApprovalToolTags) {
        this.fullAccess = fullAccess;
        Set<String> tags = new LinkedHashSet<>();
        if (autoApprovalToolTags != null) {
            for (String tag : autoApprovalToolTags) {
                if (tag != null && !tag.isEmpty()) {
                    tags.add(tag);
                }
            }
        }
        this.autoApprovalToolTags = Collections.unmodifiableSet(tags);
    }

    @Override
    public boolean needApproval(ToolCallRequest call, ToolDefinition def, HitlAgentContext ctx) {
        if (fullAccess) {
            return false;
        }
        if (def == null) {
            return true;
        }
        Set<String> tags = def.getTags();
        if (tags == null || tags.isEmpty()) {
            return true;
        }
        // auto 标签快捷放行：与旧前端判定一致
        if (tags.contains(AiTags.AUTO_VALUE) && autoApprovalToolTags.contains(AiTags.AUTO_VALUE)) {
            return false;
        }
        // 所有标签都包含在前端自动审批标签内才放行
        for (String tag : tags) {
            if (!autoApprovalToolTags.contains(tag)) {
                return true;
            }
        }
        return false;
    }

    public boolean isFullAccess() {
        return fullAccess;
    }

    public Set<String> getAutoApprovalToolTags() {
        return autoApprovalToolTags;
    }
}
