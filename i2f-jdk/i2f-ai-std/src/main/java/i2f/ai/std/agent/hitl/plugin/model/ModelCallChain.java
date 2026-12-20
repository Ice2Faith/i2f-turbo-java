package i2f.ai.std.agent.hitl.plugin.model;

import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;

/**
 * 模型调用责任链
 * <p>
 * 由引擎构建，沿着已排序的 {@link ModelCallAround} 链传递，终点为引擎内置模型调用。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 模型调用责任链
 */
@FunctionalInterface
public interface ModelCallChain {

    /**
     * 继续执行链中的下一个环节
     *
     * @param req 本次调用的模型请求（可被改写）
     * @return 模型响应
     */
    AssistantMessage proceed(AiRequest req) throws Throwable;
}
