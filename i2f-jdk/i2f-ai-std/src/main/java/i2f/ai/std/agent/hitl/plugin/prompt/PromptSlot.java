package i2f.ai.std.agent.hitl.plugin.prompt;

/**
 * 系统提示词槽位
 * <p>
 * 槽位枚举顺序即系统提示词在请求消息列表中的顺序（从列表头到对话消息），
 * 越稳定的内容越靠前以命中 KV Cache，越动态的内容越靠近对话消息。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 提示词槽位
 */
public enum PromptSlot {
    /**
     * 稳定系统提示词（最靠近列表头）
     */
    STABLE_SYSTEM,
    /**
     * 动态工具加载提示
     */
    TOOL_DYNAMIC,
    /**
     * 技能清单
     */
    SKILL_LIST,
    /**
     * 技能推荐
     */
    SKILL_RECOMMEND,
    /**
     * 主动 RAG 结果
     */
    RAG_POSITIVE,
    /**
     * 外部/每轮动态提示词（最靠近对话消息）
     */
    DYNAMIC_TURN
}
