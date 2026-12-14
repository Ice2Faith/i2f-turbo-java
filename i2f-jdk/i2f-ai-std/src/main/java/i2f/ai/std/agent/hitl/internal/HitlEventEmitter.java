package i2f.ai.std.agent.hitl.internal;

import i2f.ai.std.agent.hitl.HitlAgentResponse;
import i2f.ai.std.agent.hitl.event.HitlAgentEvent;

/**
 * 事件构造与发射入口
 * <p>
 * 集中所有事件的发射动作，后续若需升级为事件分发器接口，仅需替换此处的分发实现。
 * 会话负责 seq 递增、时间戳填充与同步同线程分发（单个消费者异常隔离）。
 *
 * @author Ice2Faith
 * @date 2026/12/14
 * @desc 事件发射器
 */
public class HitlEventEmitter {

    public static void emit(HitlAgentResponse session, String type, Object data) {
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
