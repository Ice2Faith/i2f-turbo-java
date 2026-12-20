package i2f.ai.std.agent.hitl.plugin.prompt;

import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;

import java.util.List;

/**
 * 提示词注入插件（变换类）
 * <p>
 * 返回带槽位的系统提示词片段，由引擎统一装配到本轮模型请求的系统消息前缀中，
 * 禁止插件直接操作模型请求消息列表头部位置。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 系统提示词注入插件
 */
public interface PromptContributor extends HitlAgentPlugin {

    /**
     * 生成本轮需要注入的系统提示词片段
     *
     * @param ctx 本轮推理上下文
     * @return 提示词片段列表，可为 null 或空；空白内容会被引擎忽略
     */
    List<PromptSection> contribute(HitlTurnContext ctx);
}
