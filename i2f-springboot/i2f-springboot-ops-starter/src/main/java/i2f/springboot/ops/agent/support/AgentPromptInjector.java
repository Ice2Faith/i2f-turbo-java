package i2f.springboot.ops.agent.support;

import i2f.ai.rest.openai.model.data.OpenAiSystemMessage;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.prompts.AgentsPrompt;
import i2f.springboot.ops.agent.data.AgentEventTypes;
import i2f.springboot.ops.agent.data.AgentOperateDto;
import i2f.springboot.ops.agent.service.AgentActiveRun;
import i2f.springboot.ops.openai.data.OpenAiMessageVo;
import i2f.springboot.ops.openai.tool.impl.LoopEngineeringTools;
import i2f.springboot.ops.openai.tool.impl.SessionRecordTools;
import i2f.springboot.ops.openai.tool.impl.TruthStoreTools;

import java.security.SecureRandom;
import java.util.List;

/**
 * 请求种子消息的系统提示词注入器
 * <p>
 * 对齐旧 OpenAiOpsController 在推理前的系统提示词注入顺序与条件：
 * <ol>
 *     <li>SessionRecord 指南（不受 needInject 控制）→ {@code echo_system_inject}</li>
 *     <li>Truth 关键事实内容（不受 needInject 控制，补 {@code # 关键事实} 前缀）→ {@code echo_truth_content}</li>
 *     <li>AgentsMarkdown（needInject）→ {@code echo_system_inject}</li>
 *     <li>LoopEngineering 指南（needInject）→ {@code echo_loop_engineering}</li>
 *     <li>TruthStore 使用说明（needInject）→ {@code echo_truth_prompt}</li>
 * </ol>
 * 每次注入都在种子消息头部插入 system 消息（add(0, ...)），并立即向前端回显对应事件；
 * 技能推荐/技能清单/动态工具提示由基座 {@code HitlContextInjector} 在推理轮次内承担。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc 请求系统提示词注入器
 */
public class AgentPromptInjector {

    /**
     * Truth 关键事实内容固定前缀（与旧控制器保持一致）
     */
    public static final String TRUTH_CONTENT_PREFIX = "# 关键事实\n\n";

    /**
     * 非 user/system 结尾时，低概率注入提示词的阈值（保留长周期引导能力）
     */
    public static final double NEED_INJECT_RANDOM_THRESHOLD = 0.3;

    protected final SecureRandom random;

    public AgentPromptInjector() {
        this(new SecureRandom());
    }

    public AgentPromptInjector(SecureRandom random) {
        this.random = random == null ? new SecureRandom() : random;
    }

    /**
     * 向种子消息中注入系统提示词，并向当前请求前端回显注入事件
     *
     * @param run          本次请求运行期上下文（提供请求参数与 SSE 写出器）
     * @param seedMessages 已完成前端消息转换的种子消息列表（可修改）
     */
    public void inject(AgentActiveRun run, List<HitlMessage> seedMessages) {
        if (run == null || seedMessages == null) {
            return;
        }
        AgentOperateDto req = run.getReq();
        if (req == null) {
            return;
        }
        SseSecureWriter writer = run.getWriter();
        if (writer != null && !writer.isClosed()) {
            writer.sendObject("系统提示词注入中...", AgentEventTypes.ECHO_PROGRESS);
        }

        boolean needInjectSystemPrompt = needInjectSystemPrompt(seedMessages);

        // 1. session record 指南：强化会话记忆（不受 needInject 控制）
        if (req.isEnableTools()
                && req.getSessionRecordsMap() != null
                && !req.getSessionRecordsMap().isEmpty()) {
            String content = SessionRecordTools.getSystemPrompt(req.getSessionRecordsMap());
            if (content != null && !content.isEmpty()) {
                injectSystemMessage(seedMessages, content, writer,
                        AgentEventTypes.ECHO_SYSTEM_INJECT, AgentEventTypes.ECHO_SYSTEM_INJECT);
            }
        }

        // 2. 事实内容注入（不受 needInject 控制）
        if (req.isEnableTruth()) {
            String truthContent = req.getTruthContent();
            if (truthContent != null && !truthContent.isEmpty()) {
                if (!truthContent.startsWith(TRUTH_CONTENT_PREFIX)) {
                    truthContent = TRUTH_CONTENT_PREFIX + truthContent;
                }
                injectSystemMessage(seedMessages, truthContent, writer,
                        AgentEventTypes.ECHO_TRUTH_CONTENT, AgentEventTypes.ECHO_TRUTH_CONTENT);
            }
        }

        // 3. AGENTS.md 注入（needInject）
        if (req.isEnableAgentsMarkdown() && needInjectSystemPrompt) {
            String content = AgentsPrompt.getAgentsMarkdown();
            if (content != null) {
                content = content.trim();
            }
            if (content != null && !content.isEmpty()) {
                injectSystemMessage(seedMessages, content, writer,
                        AgentEventTypes.ECHO_SYSTEM_INJECT, AgentEventTypes.ECHO_SYSTEM_INJECT);
            }
        }

        // 4. 工程化规范化指南（needInject）
        if (req.isEnableLoopEngineering() && needInjectSystemPrompt) {
            String content = LoopEngineeringTools.convertSystemPrompt();
            if (content != null && !content.isEmpty()) {
                injectSystemMessage(seedMessages, content, writer,
                        AgentEventTypes.ECHO_LOOP_ENGINEERING, AgentEventTypes.ECHO_LOOP_ENGINEERING);
            }
        }

        // 5. 事实系统使用说明（needInject）
        if (req.isEnableTruth() && needInjectSystemPrompt) {
            String content = TruthStoreTools.convertSystemPrompt();
            if (content != null && !content.isEmpty()) {
                injectSystemMessage(seedMessages, content, writer,
                        AgentEventTypes.ECHO_TRUTH_PROMPT, AgentEventTypes.ECHO_TRUTH_PROMPT);
            }
        }
    }

    /**
     * 判断本轮是否需要注入提示词
     * <p>
     * 最后一条标准消息（user/system/assistant/tool）为空或为 user/system 时注入；
     * 否则（assistant/tool，通常是工具循环中间过程）仅保留低概率注入。
     */
    protected boolean needInjectSystemPrompt(List<HitlMessage> seedMessages) {
        HitlMessage lastStdMessage = findLastStandardMessage(seedMessages);
        if (lastStdMessage == null) {
            return true;
        }
        String type = lastStdMessage.getType();
        if (HitlMessage.Type.user.equals(type) || HitlMessage.Type.system.equals(type)) {
            return true;
        }
        return nextRandomDouble() < NEED_INJECT_RANDOM_THRESHOLD;
    }

    protected HitlMessage findLastStandardMessage(List<HitlMessage> seedMessages) {
        if (seedMessages == null || seedMessages.isEmpty()) {
            return null;
        }
        for (int i = seedMessages.size() - 1; i >= 0; i--) {
            HitlMessage msg = seedMessages.get(i);
            if (msg == null || msg.getType() == null) {
                continue;
            }
            if (isStandardType(msg.getType())) {
                return msg;
            }
        }
        return null;
    }

    protected boolean isStandardType(String type) {
        if (type == null) {
            return false;
        }
        return HitlMessage.Type.user.equals(type)
                || HitlMessage.Type.assistant.equals(type)
                || HitlMessage.Type.system.equals(type)
                || HitlMessage.Type.tool.equals(type);
    }

    protected double nextRandomDouble() {
        return random.nextDouble();
    }

    /**
     * 在种子消息头部插入 system 消息并向前端回显注入事件
     */
    protected void injectSystemMessage(List<HitlMessage> seedMessages,
                                       String content,
                                       SseSecureWriter writer,
                                       String fieldType,
                                       String eventType) {
        if (content == null || content.isEmpty()) {
            return;
        }
        HitlMessage systemMsg = HitlMessage.fromAiMessage(new SystemMessage(content));
        seedMessages.add(0, systemMsg);

        if (writer == null || writer.isClosed()) {
            return;
        }
        OpenAiSystemMessage system = new OpenAiSystemMessage(content);
        OpenAiMessageVo vo = new OpenAiMessageVo();
        vo.setType(fieldType);
        if (AgentEventTypes.ECHO_SYSTEM_INJECT.equals(eventType)) {
            vo.setEcho_system_inject(system);
        } else if (AgentEventTypes.ECHO_TRUTH_CONTENT.equals(eventType)) {
            vo.setEcho_truth_content(system);
        } else if (AgentEventTypes.ECHO_LOOP_ENGINEERING.equals(eventType)) {
            vo.setEcho_loop_engineering(system);
        } else if (AgentEventTypes.ECHO_TRUTH_PROMPT.equals(eventType)) {
            vo.setEcho_truth_prompt(system);
        }
        writer.sendObject(vo, eventType);
    }
}
