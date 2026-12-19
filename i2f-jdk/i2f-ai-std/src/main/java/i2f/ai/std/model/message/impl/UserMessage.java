package i2f.ai.std.model.message.impl;

import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.file.AiFile;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/3/25 15:23
 * @desc
 */
@Data
@NoArgsConstructor
public class UserMessage implements AiMessage, BaseMutator<UserMessage> {
    protected String text;
    protected List<AiFile> files;
    protected transient Object rawMessage;

    public UserMessage(String text) {
        this.text = text;
    }

    @Override
    public Type type() {
        return Type.USER;
    }

    @Override
    public String text() {
        return text;
    }

    @Override
    public Object rawMessage() {
        return rawMessage;
    }

    @Override
    public UserMessage copy() {
        UserMessage ret = new UserMessage(text);
        if (files != null) {
            ret.setFiles(new ArrayList<>());
            for (AiFile file : files) {
                ret.getFiles().add(file.copy());
            }
        }
        return new UserMessage(text);
    }
}
