package i2f.ai.std.agent.hitl.plugin.message;

import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.model.message.AiMessage;

/**
 * 消息编解码器插件
 * <p>
 * 用于扩展 {@link HitlMessage.Type} 之外的自定义消息类型与 {@link AiMessage} 的互转及归档深拷贝；
 * 引擎在转换与归档时优先查插件注册的 {@link MessageCodec}，未命中再走内置逻辑。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 扩展消息类型编解码器
 */
public interface MessageCodec extends HitlAgentPlugin {

    /**
     * 扩展消息类型常量
     */
    String type();

    /**
     * 将自定义类型消息转换为基座 AiMessage
     */
    AiMessage toAiMessage(HitlMessage msg);

    /**
     * 将基座 AiMessage 转换为自定义类型消息，返回 null 表示不处理
     */
    default HitlMessage fromAiMessage(AiMessage msg) {
        return null;
    }

    /**
     * 深拷贝自定义类型消息，用于 historyList 归档
     */
    default HitlMessage copy(HitlMessage msg) {
        return msg == null ? null : msg.copy();
    }
}
