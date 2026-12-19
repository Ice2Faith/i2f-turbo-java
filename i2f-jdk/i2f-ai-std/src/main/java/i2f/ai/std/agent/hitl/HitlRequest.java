package i2f.ai.std.agent.hitl;

import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/12/7 10:19
 * @desc 一轮输入请求（消息列表 / action）
 */
@Data
@NoArgsConstructor
public class HitlRequest implements BaseMutator<HitlRequest> {
    /**
     * 本次请求携带的消息列表（按追加顺序）
     */
    protected List<HitlMessage> messageList = new ArrayList<>();

    /**
     * 轮次语义 action：createSession 时直接写入 Session 的 activeAction，append 时随消息在投递时写入
     */
    protected String action;

    /**
     * 轮次语义常量
     */
    public static interface Action {
        /**
         * 会话总结轮：本轮及其后的工具续跑轮独占，不投递插话，运行序列结束（finish / limited / interrupted / error）后释放
         */
        String summary = "summary";
    }

    /**
     * 追加一条 {@link HitlMessage}
     *
     * @param msg 消息载体
     * @return 当前请求，便于链式调用
     */
    public HitlRequest add(HitlMessage msg) {
        messageList.add(msg);
        return this;
    }

    /**
     * 追加快捷方法：将基座 {@link AiMessage} 包装为 {@link HitlMessage} 后加入
     *
     * @param msg 基座消息
     * @return 当前请求，便于链式调用
     * @throws IllegalArgumentException msg 为 null 或不属于受支持的消息类型时抛出
     */
    public HitlRequest add(AiMessage msg) {
        return add(HitlMessage.fromAiMessage(msg));
    }

    /**
     * 追加快捷方法：新增一条 system 文本消息
     *
     * @param text 系统提示文本
     * @return 当前请求，便于链式调用
     */
    public HitlRequest system(String text) {
        return add(new SystemMessage(text));
    }

    /**
     * 追加快捷方法：新增一条 user 文本消息
     *
     * @param text 用户输入文本
     * @return 当前请求，便于链式调用
     */
    public HitlRequest user(String text) {
        return add(new UserMessage(text));
    }

}
