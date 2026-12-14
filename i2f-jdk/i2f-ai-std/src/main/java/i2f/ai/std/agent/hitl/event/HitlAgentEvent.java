package i2f.ai.std.agent.hitl.event;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * HitlAgent 统一事件对象
 * <p>
 * 会话内同步分发，消费者按注册顺序依次接收。
 *
 * @author Ice2Faith
 * @date 2026/12/14
 * @desc 单 Session 事件模型（回显 / 控制统一载体）
 */
@Data
@NoArgsConstructor
public class HitlAgentEvent implements BaseMutator<HitlAgentEvent> {
    /**
     * 事件类型，见 {@link HitlAgentEventType}
     */
    protected String type;

    /**
     * 事件载荷，具体类型见 HitlAgentEventType 中各常量说明
     */
    protected Object data;

    /**
     * 会话内单调递增序号，从 1 开始
     */
    protected long seq;

    /**
     * 事件发射时间戳（毫秒）
     */
    protected long timestamp;
}
