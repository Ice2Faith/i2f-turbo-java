package i2f.ai.std.agent.hitl.tool.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * @author Ice2Faith
 * @date 2026/12/11 10:04
 * @desc
 */
public class AnyTagAllowHitlToolCallApprovalStrategy implements HitlToolCallApprovalStrategy {
    protected CopyOnWriteArraySet<String> allowTags = new CopyOnWriteArraySet<>();

    public AnyTagAllowHitlToolCallApprovalStrategy(Collection<String> allowTags) {
        this.allowTags.addAll(allowTags);
    }

    @Override
    public boolean needApproval(ToolCallRequest call, ToolDefinition def, HitlAgentContext ctx) {
        if (def == null) {
            return false;
        }
        Set<String> tags = def.getTags();
        if (tags == null || tags.isEmpty()) {
            return false;
        }
        for (String allowTag : allowTags) {
            if (tags.contains(allowTag)) {
                return true;
            }
        }
        return false;
    }
}
