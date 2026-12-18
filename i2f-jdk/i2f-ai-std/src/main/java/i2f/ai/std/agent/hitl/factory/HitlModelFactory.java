package i2f.ai.std.agent.hitl.factory;

import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.model.AiModel;

/**
 * @author Ice2Faith
 * @date 2026/12/18 10:50
 * @desc
 */
@FunctionalInterface
public interface HitlModelFactory {
    AiModel create(HitlAgentSession session);
}
