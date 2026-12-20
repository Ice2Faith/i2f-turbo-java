package i2f.ai.std.agent.hitl.plugin.tool;

import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.List;

/**
 * 工具来源插件
 * <p>
 * 提供非 ToolManager 来源的额外工具定义，参与本轮工具过滤链。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 额外工具来源插件
 */
public interface ToolContributor extends HitlAgentPlugin {

    /**
     * 贡献额外工具定义
     */
    List<ToolDefinition> contributeTools(HitlTurnContext ctx);
}
