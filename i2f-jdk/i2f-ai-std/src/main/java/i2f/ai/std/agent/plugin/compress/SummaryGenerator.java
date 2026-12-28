package i2f.ai.std.agent.plugin.compress;

import i2f.ai.std.agent.HitlMessage;
import i2f.ai.std.agent.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.plugin.HitlTurnContext;

/**
 * 总结摘要生成插件
 * <p>
 * 自定义总结轮的摘要消息生成方式（如摘要提示词或摘要来源），
 * 总结结果的重组仍由引擎在内置总结流程中完成。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 总结摘要生成插件
 */
public interface SummaryGenerator extends HitlAgentPlugin {

    /**
     * 生成总结轮摘要消息
     *
     * @param ctx 本轮推理上下文
     * @return 摘要消息；返回 null 时回退内置摘要消息
     */
    HitlMessage generate(HitlTurnContext ctx);
}
