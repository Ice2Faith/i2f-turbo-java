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
 * 审批判定语义（全量放行由基座 {@code FullAccessHitlToolCallApprovalStrategy} 承担）：
 * <ol>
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
     * 前端配置的自动审批工具标签集合（非空，不可变）
     */
    protected final Set<String> autoApprovalToolTags;

    /**
     * 创建审批策略
     *
     * @param autoApprovalToolTags 前端配置的自动审批工具标签集合（为 null 时视为空集合）
     */
    public AgentApprovalStrategy(Collection<String> autoApprovalToolTags) {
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

    /**
     * 判定工具调用是否需要人工审批
     *
     * @param call 工具调用请求
     * @param def  工具定义（为 null 时需要审批）
     * @param ctx  控制面配置
     * @return true 表示需要审批；false 表示自动放行
     */
    @Override
    public boolean needApproval(ToolCallRequest call, ToolDefinition def, HitlAgentContext ctx) {
        if (def == null) {
            return true;
        }
        Set<String> tags = def.getTags();
        if (tags == null || tags.isEmpty()) {
            return true;
        }
        // auto 标签快捷放行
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

    /**
     * 获取前端自动审批工具标签集合（不可变）
     */
    public Set<String> getAutoApprovalToolTags() {
        return autoApprovalToolTags;
    }
}
