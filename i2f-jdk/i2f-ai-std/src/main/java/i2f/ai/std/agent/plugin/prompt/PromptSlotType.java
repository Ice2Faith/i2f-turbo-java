package i2f.ai.std.agent.plugin.prompt;

/**
 * 槽位稳定性类型
 * <p>
 * 稳定内容随会话不变，装配为头部 SystemMessage（命中 KV Cache 前缀）；
 * 动态内容可能随轮次变化，聚合到尾部消息（发送时追加，不落历史）。
 *
 * @author Ice2Faith
 * @date 2026/12/31
 * @desc 槽位稳定性类型
 */
public enum PromptSlotType {
    /**
     * 稳定内容：随会话不变，装配为头部 SystemMessage（命中 KV Cache 前缀）
     */
    STABLE,
    /**
     * 动态内容：可能随轮次变化，聚合到尾部消息（发送时追加，不落历史）
     */
    DYNAMIC
}
