package i2f.ai.std.agent.hitl.service;

import i2f.ai.std.agent.hitl.event.HitlAgentEvent;

import java.util.function.Consumer;

/**
 * Hitl 声明式服务事件消费者
 * <p>
 * 用于订阅声明式服务会话运行期间发射的 {@link HitlAgentEvent}，等价于 {@link Consumer}{@code <HitlAgentEvent>}，
 * 单独定义以便在声明式服务上下文中表达语义。
 *
 * @author Ice2Faith
 * @date 2026/12/18 20:56
 * @desc Hitl 声明式服务事件消费者函数式接口
 */
@FunctionalInterface
public interface HitlServiceEventConsumer extends Consumer<HitlAgentEvent> {
}
