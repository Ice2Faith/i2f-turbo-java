package i2f.ai.std.agent.hitl.plugin.model;

import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;

/**
 * 模型调用环绕插件（around 链）
 * <p>
 * 包裹模型调用，可用于重试、降级、缓存、短路；order 越小越靠外层。
 * 异常向上抛出，由引擎统一进入 error 状态。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 模型调用环绕插件
 */
public interface ModelCallAround extends HitlAgentPlugin {

    /**
     * 环绕模型调用
     *
     * @param ctx  本轮推理上下文
     * @param req  模型请求
     * @param next 链中的下一个环节
     * @return 模型响应
     */
    AssistantMessage invoke(HitlTurnContext ctx, AiRequest req, ModelCallChain next) throws Throwable;
}
