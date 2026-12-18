package i2f.ai.std.agent.hitl.service;

import i2f.ai.std.agent.hitl.HitlAgentSession;

/**
 * @author Ice2Faith
 * @date 2026/12/18 20:54
 * @desc
 */
@FunctionalInterface
public interface HitlServiceSessionMutator {
    void mutate(HitlAgentSession session);
}
