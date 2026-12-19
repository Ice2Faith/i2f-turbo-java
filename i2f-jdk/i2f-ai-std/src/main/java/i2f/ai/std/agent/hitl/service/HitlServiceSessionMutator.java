package i2f.ai.std.agent.hitl.service;

import i2f.ai.std.agent.hitl.HitlAgentSession;

/**
 * Hitl 声明式服务会话改写器
 * <p>
 * 在代理完成会话创建、运行时上下文覆盖与事件挂接之后、调用 {@code HitlAgent.append} 驱动之前回调，
 * 允许调用方调整会话数据面（如预置审批表、预执行结果、扩展参数等）。
 *
 * @author Ice2Faith
 * @date 2026/12/18 20:54
 * @desc Hitl 声明式服务会话改写函数式接口
 */
@FunctionalInterface
public interface HitlServiceSessionMutator {
    /**
     * 回调改写会话
     *
     * @param session 当前服务调用创建的会话
     */
    void mutate(HitlAgentSession session);
}
