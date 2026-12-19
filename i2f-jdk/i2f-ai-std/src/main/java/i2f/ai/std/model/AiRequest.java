package i2f.ai.std.model;

import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/3/25 15:20
 * @desc
 */
@Data
@NoArgsConstructor
public class AiRequest implements BaseMutator<AiRequest> {
    protected List<AiMessage> messageList;
    protected List<ToolDefinition> toolList;

    public AiRequest messageList(List<AiMessage> messageList) {
        this.messageList = messageList;
        return this;
    }

    public AiRequest toolMap(List<ToolDefinition> toolList) {
        this.toolList = toolList;
        return this;
    }

    public AiRequest user(AiMessage msg) {
        if (messageList == null) {
            messageList = new ArrayList<>();
        }
        messageList.add(msg);
        return this;
    }

    public AiRequest user(String content) {
        if (messageList == null) {
            messageList = new ArrayList<>();
        }
        messageList.add(new UserMessage(content));
        return this;
    }

    public AiRequest system(String content) {
        if (messageList == null) {
            messageList = new ArrayList<>();
        }
        messageList.add(new SystemMessage(content));
        return this;
    }

    public AiRequest tool(ToolDefinition definition) {
        if (toolList == null) {
            toolList = new ArrayList<>();
        }
        toolList.add(definition);
        return this;
    }

    public AiRequest tools(List<ToolDefinition> list) {
        if (toolList == null) {
            toolList = new ArrayList<>();
        }
        toolList.addAll(list);
        return this;
    }

    public AiRequest tools(Collection<ToolDefinition> list) {
        if (toolList == null) {
            toolList = new ArrayList<>();
        }
        toolList.addAll(list);
        return this;
    }

}
