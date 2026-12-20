package i2f.ai.std.agent.hitl.plugin.message;

import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;

/**
 * 消息生命周期观察插件（观察类）
 * <p>
 * 在引擎定义的消息阶段回调，用于只读观察或原地规范化消息；
 * 引擎负责最终写入与配对修复，插件不直接修改 session.messageList 结构。
 * 观察类异常被隔离，不影响推理流程。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 消息生命周期钩子
 */
public interface MessageLifecycleHook extends HitlAgentPlugin {

    /**
     * 消息阶段回调
     *
     * @param stage 生命周期阶段
     * @param ctx   本轮推理上下文
     * @param msg   当前阶段消息，列表级阶段为 null
     */
    default void onMessage(HitlMessageStage stage, HitlTurnContext ctx, HitlMessage msg) {
    }
}
