package i2f.ai.std.agent.hitl.plugin.model;

import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;

/**
 * 模型调用前后处理插件
 * <p>
 * 提供模型路由（resolveModel）、请求改写（beforeModel）、流式分片观察（onChunk）与响应后处理（afterModel）。
 * resolveModel / beforeModel / afterModel 为按序归约的变换类钩子；onChunk 为观察类钩子（异常隔离）。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 模型调用钩子插件
 */
public interface ModelCallHook extends HitlAgentPlugin {

    /**
     * 模型路由：按任务/会话选择不同模型，默认返回原模型
     */
    default AiModel resolveModel(HitlTurnContext ctx, AiModel origin) {
        return origin;
    }

    /**
     * 模型调用前改写请求（消息、工具、参数等）
     */
    default AiRequest beforeModel(HitlTurnContext ctx, AiRequest req) {
        return req;
    }

    /**
     * 流式推理增量分片回调（在分片合并前触发，请勿长时间阻塞）
     */
    default void onChunk(HitlTurnContext ctx, AssistantMessageChunk chunk) {
    }

    /**
     * 模型调用后处理响应（响应清洗、补充字段、用量统计等）
     */
    default AssistantMessage afterModel(HitlTurnContext ctx, AiRequest req, AssistantMessage resp) {
        return resp;
    }
}
