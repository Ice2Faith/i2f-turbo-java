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
 * HitlAgent 会话消息载体
 * <p>
 * 以 {@code type} 区分消息形态：标准类型 user / assistant / system / tool 与扩展类型 summary，
 * 对应负载字段直接持有基座 {@link AiMessage} 的具体实现，负责与 {@code AiMessage} 互转及深拷贝。
 *
 * @author Ice2Faith
 * @date 2026/12/7 10:21
 * @desc 会话消息载体（标准类型 + summary 扩展类型）
 */
@Data
@NoArgsConstructor
public class HitlMessage implements BaseMutator<HitlMessage> {
    /**
     * 消息类型常量
     */
    public static interface Type {
        /**
         * 用户消息
         */
        String user = "user";
        /**
         * 助手消息
         */
        String assistant = "assistant";
        /**
         * 系统消息
         */
        String system = "system";
        /**
         * 工具结果消息
         */
        String tool = "tool";

        /**
         * 标准消息类型集合（不含扩展类型）
         */
        String[] stdTypes = {
                user, assistant, system, tool
        };
        // 拓展类型
        /**
         * 会话总结轮扩展类型，负载为 {@code summary} 字段中的 {@link UserMessage}
         */
        String summary = "summary";
    }

    /**
     * 消息类型，取值见 {@link Type}
     */
    protected String type;

    /**
     * type=user 时的消息负载
     */
    protected UserMessage user;
    /**
     * type=assistant 时的消息负载
     */
    protected AssistantMessage assistant;
    /**
     * type=system 时的消息负载
     */
    protected SystemMessage system;
    /**
     * type=tool 时的消息负载
     */
    protected ToolMessage tool;

    /**
     * type=summary 时的消息负载
     */
    protected UserMessage summary;

    /**
     * 转换为基座 {@link AiMessage}
     *
     * @return 对应类型的消息负载；type 为空或未识别时返回 null
     */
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

    /**
     * 由基座 {@link AiMessage} 构造消息载体
     *
     * @param msg 基座消息（user / assistant / system / tool 实现类）
     * @return 对应类型的 {@link HitlMessage}
     * @throws IllegalArgumentException msg 为 null 或不属于受支持的消息类型时抛出
     */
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

    /**
     * 构造会话总结轮消息（type=summary，负载为固定提示词的 {@link UserMessage}）
     *
     * @param needContinue 是否要求模型在总结完成后立即停止生成（对应需要后续 continue 续跑的场景）
     * @return 总结消息载体
     */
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
