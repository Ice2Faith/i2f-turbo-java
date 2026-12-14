package i2f.ai.std.agent.hitl.store;

import i2f.ai.std.agent.hitl.HitlAgentSession;

/**
 * HitlAgent 会话持久化存储抽象
 * <p>
 * 将单 Session 数据面 {@link HitlAgentSession} 进行 JSON 序列化保存与反序列化恢复；
 * 默认提供基于本地文件系统的实现 {@link DefaultHitlAgentSessionStore}，
 * 使用方可按自己的存储方案（数据库 / Redis / 对象存储等）实现本接口完成持久化与恢复。
 *
 * @author Ice2Faith
 * @date 2026/12/14
 * @desc 会话持久化存储契约
 */
public interface HitlAgentSessionStore {

    /**
     * 持久化保存会话数据面快照
     *
     * @param session 会话数据面，不能为 null；sessionId 为空时将先生成并回填
     */
    void store(HitlAgentSession session);

    /**
     * 按会话标识加载会话数据面快照
     *
     * @param sessionId 会话标识，不能为空
     * @return 恢复的会话数据面；不存在时返回 null
     */
    HitlAgentSession load(String sessionId);
}
