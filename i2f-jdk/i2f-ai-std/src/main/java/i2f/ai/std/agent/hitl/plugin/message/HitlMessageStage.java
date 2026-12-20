package i2f.ai.std.agent.hitl.plugin.message;

/**
 * 消息生命周期阶段
 * <p>
 * 由引擎在固定位置触发，不开放自定义字符串阶段。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 消息生命周期阶段
 */
public enum HitlMessageStage {
    /**
     * append 入队后（当前消息：入队消息）
     */
    APPEND_ENQUEUED,
    /**
     * drainPendingMessages 投递时，echo_interject 之后写入历史（当前消息：投递消息）
     */
    INTERJECT_DELIVERED,
    /**
     * 每轮 inferRound 消息转换前（当前消息：历史消息）
     */
    HISTORY_READY,
    /**
     * 模型返回并写入历史时（当前消息：assistant 消息）
     */
    ASSISTANT_RECEIVED,
    /**
     * assistant 携带 tool_calls 进入审批判定前（当前消息：assistant 消息）
     */
    TOOL_REQUESTS_PARSED,
    /**
     * 工具结果回填历史时（当前消息：tool 消息）
     */
    TOOL_RESULT_APPENDED,
    /**
     * 压缩 / 截断 / 总结替换历史后（当前消息：null，历史见 session.messageList）
     */
    HISTORY_COMPRESSED,
    /**
     * 被丢弃消息归档到 historyList 后（当前消息：归档消息副本）
     */
    HISTORY_ARCHIVED,
    /**
     * 总结结果重组历史后（当前消息：null，历史见 session.messageList）
     */
    SUMMARY_RESOLVED,
    /**
     * 单轮末尾清理前（当前消息：null）
     */
    TURN_FINISHED
}
