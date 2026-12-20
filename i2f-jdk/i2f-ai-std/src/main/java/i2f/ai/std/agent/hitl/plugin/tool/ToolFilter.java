package i2f.ai.std.agent.hitl.plugin.tool;

import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * 工具裁剪插件（变换类）
 * <p>
 * 按序归约本轮暴露给模型的工具列表；保护名单由引擎做最终保底，
 * 插件裁剪不会误伤框架固定工具与各插件声明的保护工具。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 工具裁剪插件
 */
public interface ToolFilter extends HitlAgentPlugin {

    /**
     * 裁剪工具列表
     *
     * @param ctx   本轮推理上下文
     * @param tools 当前工具列表
     * @return 裁剪后的工具列表；返回 null 表示保持不变
     */
    default List<ToolDefinition> filter(HitlTurnContext ctx, List<ToolDefinition> tools) {
        return tools;
    }

    /**
     * 贡献本轮需要保护的工具名（引擎最终保底保留）
     */
    default Set<String> protectedToolNames(HitlTurnContext ctx) {
        return Collections.emptySet();
    }
}
