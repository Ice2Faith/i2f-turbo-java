package i2f.ai.std.agent.hitl;

import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/7 10:21
 * @desc
 */
@Data
@NoArgsConstructor
public class HitlMessage implements BaseMutator<HitlMessage> {
    public static interface Type {
        String user = "user";
        String assistant = "assistant";
        String system = "system";
        String tool = "tool";

        String[] stdTypes = {
                user, assistant, system, tool
        };
        // 拓展类型
        String summary = "summary";
    }

    protected String type;

    protected UserMessage user;
    protected AssistantMessage assistant;
    protected SystemMessage system;
    protected ToolMessage tool;

    protected UserMessage summary;

    public AiMessage toAiMessage() {
        if (Type.user.equals(type)) {
            return user;
        } else if (Type.assistant.equals(type)) {
            return assistant;
        } else if (Type.system.equals(type)) {
            return system;
        } else if (Type.tool.equals(type)) {
            return tool;
        } else if (Type.summary.equals(type)) {
            return summary;
        }
        return null;
    }

    public static HitlMessage fromAiMessage(AiMessage msg) {
        if (msg instanceof UserMessage) {
            return new HitlMessage().toMutator()
                    .set(u -> u::setType, Type.user)
                    .set(u -> u::setUser, (UserMessage) msg)
                    .done();
        } else if (msg instanceof AssistantMessage) {
            return new HitlMessage().toMutator()
                    .set(u -> u::setType, Type.assistant)
                    .set(u -> u::setAssistant, (AssistantMessage) msg)
                    .done();
        } else if (msg instanceof ToolMessage) {
            return new HitlMessage().toMutator()
                    .set(u -> u::setType, Type.tool)
                    .set(u -> u::setTool, (ToolMessage) msg)
                    .done();
        } else if (msg instanceof SystemMessage) {
            return new HitlMessage().toMutator()
                    .set(u -> u::setType, Type.system)
                    .set(u -> u::setSystem, (SystemMessage) msg)
                    .done();
        }
        throw new IllegalArgumentException("un-support cast type: " + (msg == null ? null : msg.getClass()));
    }

    public static HitlMessage fromSummary(boolean needContinue) {
        String content = "Summarize all previous conversations, keep it brief, accurate, and to the point. " +
                "Unfinished tasks, to-dos, task progress, session record types, interaction/tool/etc. preferences, and key user information or issues. " +
                "This is to ensure that the remaining tasks can be seamlessly continued after summarization, since all previous context will be lost and only the summary will remain. " +
                (needContinue ? "Must stop generating immediately after finishing the summary. " : "") +
                "Response with before user question language.";
        return new HitlMessage().toMutator()
                .set(u -> u::setType, Type.summary)
                .set(u -> u::setSummary, new UserMessage(content))
                .done();
    }

    /**
     * 创建消息副本：深拷贝委托内部 AiMessage.copy()，rawMessage 等 transient 字段不复制，
     * 用于历史归档快照，避免后续回收/压缩对活跃消息的修改影响归档内容
     */
    public HitlMessage copy() {
        if (type == null) {
            return null;
        }
        HitlMessage ret = new HitlMessage();
        ret.setType(type);
        if (user != null) {
            ret.setUser(user.copy());
        }
        if (assistant != null) {
            ret.setAssistant(assistant.copy());
        }
        if (system != null) {
            ret.setSystem(system.copy());
        }
        if (tool != null) {
            ret.setTool(tool.copy());
        }
        if (summary != null) {
            ret.setSummary(summary.copy());
        }
        return ret;
    }
}
