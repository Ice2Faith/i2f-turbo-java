package i2f.ai.std.agent.plugin.prompt;

/**
 * 标准提示词槽位（类似 JDBCType 实现 SQLType）：承载框架内置 6 个槽位
 * <p>
 * 枚举声明顺序即同类型内标准槽位的装配顺序（从列表头到对话消息），
 * 越稳定的内容越靠前以命中 KV Cache，越动态的内容越靠近对话消息。
 *
 * @author Ice2Faith
 * @date 2026/12/31
 * @desc 标准提示词槽位
 */
public enum StdPromptSlot implements PromptSlot {
    /**
     * 稳定系统提示词（最靠近列表头）
     */
    STABLE_SYSTEM(PromptSlotType.STABLE),
    /**
     * 动态工具加载提示（静态文本）
     */
    TOOL_DYNAMIC(PromptSlotType.STABLE),
    /**
     * 技能清单
     */
    SKILL_LIST(PromptSlotType.DYNAMIC),
    /**
     * 技能推荐
     */
    SKILL_RECOMMEND(PromptSlotType.DYNAMIC),
    /**
     * 主动 RAG 结果
     */
    RAG_POSITIVE(PromptSlotType.DYNAMIC),
    /**
     * 外部/每轮动态提示词（最靠近对话消息）
     */
    DYNAMIC_TURN(PromptSlotType.DYNAMIC);

    private final PromptSlotType slotType;

    StdPromptSlot(PromptSlotType slotType) {
        this.slotType = slotType;
    }

    @Override
    public PromptSlotType getSlotType() {
        return slotType;
    }

    @Override
    public String getSlot() {
        return name();
    }

    /**
     * 标准槽位序号（非标准槽位返回 -1），供装配排序使用
     */
    public static int ordinalOf(PromptSlot slot) {
        return slot instanceof StdPromptSlot ? ((StdPromptSlot) slot).ordinal() : -1;
    }
}
