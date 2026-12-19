package i2f.ai.std.agent.hitl.internal;

import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.event.HitlAgentEvent;

/**
 * 事件构造与发射入口
 * <p>
 * 集中所有事件的构造与发射动作；事件的分发由会话负责（seq 递增、时间戳填充、
 * 同步同线程按注册顺序调用消费者，单个消费者异常隔离）。
 *
 * @author Ice2Faith
 * @date 2026/12/14
 * @desc 事件发射器
 */
public class HitlEventEmitter {

    /**
     * 构造事件并交由会话分发
     *
     * @param session 目标会话（为空时直接忽略）
     * @param type    事件类型，取值见 {@link i2f.ai.std.agent.hitl.event.HitlAgentEventType}（为空时直接忽略）
     * @param data    事件载荷，可为 null
     */
    public static void emit(HitlAgentSession session, String type, Object data) {
        if (session == null || type == null || type.isEmpty()) {
            return;
        }
        HitlAgentEvent event = new HitlAgentEvent();
        event.setType(type);
        event.setData(data);
        event.setTimestamp(System.currentTimeMillis());
        session.fireEvent(event);
    }

}
