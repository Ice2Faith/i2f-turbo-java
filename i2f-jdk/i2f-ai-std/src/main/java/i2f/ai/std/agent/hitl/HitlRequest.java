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
    protected List<HitlMessage> messageList = new ArrayList<>();

    /**
     * 轮次语义 action：createSession 时直接写入 Session 的 activeAction，append 时随消息在投递时写入
     */
    protected String action;

    public static interface Action {
        /**
         * 会话总结轮：本轮及其后的工具续跑轮独占，不投递插话，运行序列结束（finish / limited / interrupted / error）后释放
         */
        String summary = "summary";
    }

    public HitlRequest add(HitlMessage msg) {
        messageList.add(msg);
        return this;
    }

    public HitlRequest add(AiMessage msg) {
        return add(HitlMessage.fromAiMessage(msg));
    }

    public HitlRequest system(String text) {
        return add(new SystemMessage(text));
    }

    public HitlRequest user(String text) {
        return add(new UserMessage(text));
    }

}
