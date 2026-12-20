package i2f.ai.std.agent.hitl.plugin.prompt;

import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 系统提示词片段
 * <p>
 * 由 {@link PromptContributor} 返回，声明槽位、同槽位排序、内容与回显事件类型；
 * 引擎按 {@code (slot.ordinal(), order, 注册顺序)} 稳定排序后统一重建系统消息前缀。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 系统提示词片段
 */
@Data
@NoArgsConstructor
public class PromptSection {
    /**
     * 提示词槽位
     */
    protected PromptSlot slot = PromptSlot.DYNAMIC_TURN;
    /**
     * 同槽位内排序，越小越靠前
     */
    protected int order;
    /**
     * 提示词内容
     */
    protected String content;
    /**
     * 回显事件类型，默认 echo_system_inject
     */
    protected String eventType = HitlAgentEventType.ECHO_SYSTEM_INJECT;

    public static PromptSection of(PromptSlot slot, String content) {
        return of(slot, 0, content, HitlAgentEventType.ECHO_SYSTEM_INJECT);
    }

    public static PromptSection of(PromptSlot slot, int order, String content, String eventType) {
        PromptSection section = new PromptSection();
        section.setSlot(slot == null ? PromptSlot.DYNAMIC_TURN : slot);
        section.setOrder(order);
        section.setContent(content);
        section.setEventType(eventType == null || eventType.isEmpty()
                ? HitlAgentEventType.ECHO_SYSTEM_INJECT : eventType);
        return section;
    }
}
