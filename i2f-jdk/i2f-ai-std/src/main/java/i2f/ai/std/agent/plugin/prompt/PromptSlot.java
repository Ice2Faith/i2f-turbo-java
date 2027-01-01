package i2f.ai.std.agent.plugin.prompt;

/**
 * 提示词槽位（类似 JDBC SQLType 接口）：声明稳定性类型与槽位标识，支持第三方自定义槽位
 * <p>
 * 框架内置 6 个标准槽位由 {@link StdPromptSlot} 枚举实现本接口（类似 {@code JDBCType} 实现 {@code SQLType}），
 * 第三方可自定义槽位实现本接口接入，分流与排序逻辑零改动。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 提示词槽位
 */
public interface PromptSlot {
    /**
     * 槽位稳定性类型（STABLE 头部插入 / DYNAMIC 尾部聚合）
     */
    PromptSlotType getSlotType();

    /**
     * 槽位标识（标准槽位为枚举名）
     */
    String getSlot();
}
