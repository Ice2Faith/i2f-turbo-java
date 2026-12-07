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
 * @desc
 */
@Data
@NoArgsConstructor
public class HitlRequest implements BaseMutator<HitlRequest> {
    protected List<HitlMessage> messageList = new ArrayList<>();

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
