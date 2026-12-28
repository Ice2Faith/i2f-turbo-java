package i2f.ai.std.model.message.impl;

import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.file.AiFile;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/3/25 15:23
 * @desc
 */
@Data
@NoArgsConstructor
public class UserMessage implements AiMessage, BaseMutator<UserMessage> {
    protected final String type = Type.USER.name();
    protected String text;
    protected List<AiFile> files;
    protected transient Object rawMessage;
    protected Map<String, Object> metadata;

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
    public Map<String, Object> metadata() {
        return metadata;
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
        if (metadata != null) {
            ret.setMetadata(new HashMap<>(metadata));
        }
        return new UserMessage(text);
    }
}
