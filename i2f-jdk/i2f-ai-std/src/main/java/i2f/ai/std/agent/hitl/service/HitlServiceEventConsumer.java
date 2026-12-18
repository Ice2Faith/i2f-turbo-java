package i2f.ai.std.agent.hitl.service;

import i2f.ai.std.agent.hitl.event.HitlAgentEvent;

import java.util.function.Consumer;

/**
 * @author Ice2Faith
 * @date 2026/12/18 20:56
 * @desc
 */
@FunctionalInterface
public interface HitlServiceEventConsumer extends Consumer<HitlAgentEvent> {
}