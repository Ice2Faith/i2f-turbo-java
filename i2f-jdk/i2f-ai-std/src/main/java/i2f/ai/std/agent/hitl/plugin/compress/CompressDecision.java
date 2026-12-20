package i2f.ai.std.agent.hitl.plugin.compress;

import i2f.ai.std.agent.hitl.HitlMessage;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 历史压缩决策
 * <p>
 * 插件只产出决策，由引擎统一执行配对修复、归档、替换与阶段事件，避免插件直接替换 session.messageList。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 历史压缩决策
 */
@Data
@NoArgsConstructor
public class CompressDecision {
    /**
     * 是否触发压缩（false 表示策略不命中）
     */
    protected boolean triggered;
    /**
     * 压缩后保留的完整消息列表（替换 session.messageList）
     */
    protected List<HitlMessage> messageList;
    /**
     * 需要追加的摘要消息（如总结轮），可为 null
     */
    protected HitlMessage summaryMessage;
    /**
     * 是否在总结完成后暂停 summary_done（预留）
     */
    protected boolean pauseAfter;
    /**
     * 诊断信息（可选）
     */
    protected String reason;

    public static CompressDecision notTriggered() {
        return new CompressDecision();
    }

    public static CompressDecision triggered(List<HitlMessage> messageList) {
        CompressDecision decision = new CompressDecision();
        decision.setTriggered(true);
        decision.setMessageList(messageList);
        return decision;
    }
}
