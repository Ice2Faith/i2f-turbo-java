package i2f.springboot.ops.agent.support;

import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.HitlPromptInjector;
import i2f.ai.std.agent.hitl.internal.HitlContextInjector;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.prompts.AgentsPrompt;
import i2f.springboot.ops.agent.data.AgentEventTypes;
import i2f.springboot.ops.agent.data.AgentOperateDto;
import i2f.springboot.ops.agent.data.AiMessageVo;
import i2f.springboot.ops.openai.tool.impl.LoopEngineeringTools;
import i2f.springboot.ops.openai.tool.impl.SessionRecordTools;
import i2f.springboot.ops.openai.tool.impl.TruthStoreTools;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 请求级系统提示词注入器（基座 {@link HitlPromptInjector} 实现）
 * <p>
 * 通过 {@link HitlAgentSession#setPromptInjector(HitlPromptInjector)} 挂接到临时会话，
 * 由基座 {@code HitlContextInjector#injectPrompt} 在每轮推理构建模型请求时回调，
 * 注入内容仅写入本轮模型请求、不写入 Session 历史。
 * <p>
 * 提示词在模型请求头部的顺序：
 * <ol>
 *     <li>TruthStore 使用说明（needInject）→ {@code echo_truth_prompt}</li>
 *     <li>LoopEngineering 指南（needInject）→ {@code echo_loop_engineering}</li>
 *     <li>AgentsMarkdown（needInject）→ {@code echo_system_inject}</li>
 *     <li>Truth 关键事实内容（不受 needInject 控制，补 {@code # 关键事实} 前缀）→ {@code echo_truth_content}</li>
 *     <li>SessionRecord 指南（不受 needInject 控制）→ {@code echo_system_inject}</li>
 * </ol>
 * 基座统一发射 {@code echo_system_inject} 事件，本类在 session.extensions 中按基座的发射顺序
 * 预构建 {@link AiMessageVo} 载体队列，由 {@link AgentEventBridge} 直接消费并回显对应的细分事件；
 * 技能推荐/技能清单/动态工具提示由基座 {@code HitlContextInjector} 在推理轮次内承担。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc 请求系统提示词注入器
 */
public class AgentPromptInjector implements HitlPromptInjector {

    /**
     * Truth 关键事实内容固定前缀
     */
    public static final String TRUTH_CONTENT_PREFIX = "# 关键事实\n\n";

    /**
     * 非 user/system 结尾时，低概率注入提示词的阈值（保留长周期引导能力）
     */
    public static final double NEED_INJECT_RANDOM_THRESHOLD = 0.3;

    /**
     * session.extensions 扩展键：按基座发射顺序预构建的提示词消息载体队列（{@code Queue<AiMessageVo>}）
     */
    public static final String SESSION_EXT_PROMPT_MESSAGES = "agent.promptMessages";

    protected final SecureRandom random;

    /**
     * 本次请求参数（为 null 时不注入，仅用于共享随机源/判断入口）
     */
    protected final AgentOperateDto req;

    /**
     * 本次请求是否需要注入引导类提示词（由种子消息计算一次后固定）
     */
    protected final boolean needInject;

    /**
     * 本次请求的提示词载体列表懒缓存（条件只依赖请求参数，运行期内不变）
     */
    protected volatile List<AiMessageVo> cachedPrompts;

    /**
     * 创建不带请求参数的注入器（不执行任何注入，仅作为请求级注入器的随机源模板）
     */
    public AgentPromptInjector() {
        this(new SecureRandom(), null, false);
    }

    /**
     * 使用自定义随机源创建不带请求参数的注入器
     *
     * @param random 随机源（为 null 时使用新 {@link SecureRandom}）
     */
    public AgentPromptInjector(SecureRandom random) {
        this(random, null, false);
    }

    /**
     * 创建请求级注入器（使用新随机源）
     *
     * @param req        本次请求参数（为 null 时不注入）
     * @param needInject 是否需要注入引导类提示词
     */
    public AgentPromptInjector(AgentOperateDto req, boolean needInject) {
        this(new SecureRandom(), req, needInject);
    }

    /**
     * 创建请求级注入器
     *
     * @param random     随机源（为 null 时使用新 {@link SecureRandom}）
     * @param req        本次请求参数（为 null 时不注入）
     * @param needInject 是否需要注入引导类提示词
     */
    public AgentPromptInjector(SecureRandom random, AgentOperateDto req, boolean needInject) {
        this.random = random == null ? new SecureRandom() : random;
        this.req = req;
        this.needInject = needInject;
    }

    /**
     * 基于当前注入器（复用随机源）创建请求级注入器
     */
    public AgentPromptInjector forRequest(AgentOperateDto req, boolean needInject) {
        return new AgentPromptInjector(this.random, req, needInject);
    }

    /**
     * 注入本轮额外系统提示词（由基座在每轮推理构建模型请求时回调）
     *
     * @param session 当前会话
     * @return 系统提示词列表（顺序即模型请求头部的最终顺序）
     */
    @Override
    public List<String> inject(HitlAgentSession session) {
        if (session == null || req == null) {
            return Collections.emptyList();
        }
        List<AiMessageVo> items = requirePrompts();
        if (items.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> prompts = new ArrayList<>(items.size());
        for (AiMessageVo item : items) {
            SystemMessage system = AgentMessageConverter.extractSystemEventMessage(item);
            prompts.add(system == null ? null : system.getText());
        }
        // 基座 HitlContextInjector 按逆序（从后往前）发射注入提示词，这里按相同的发射顺序构建 AiMessageVo 队列
        Queue<AiMessageVo> messageQueue = new ConcurrentLinkedQueue<>();
        for (int i = items.size() - 1; i >= 0; i--) {
            messageQueue.add(items.get(i));
        }
        // 记录预构建的提示词消息载体，供事件桥接器直接发送对应的前端细分事件
        session.extension(SESSION_EXT_PROMPT_MESSAGES, messageQueue);
        return prompts;
    }

    /**
     * 判断本轮是否需要注入引导类提示词
     * <p>
     * 最后一条标准消息（user/system/assistant/tool）为空或为 user/system 时注入；
     * 否则（assistant/tool，通常是工具循环中间过程）仅保留低概率注入。
     */
    public boolean needInjectSystemPrompt(List<HitlMessage> seedMessages) {
        HitlMessage lastStdMessage = HitlContextInjector.findLastStdMessage(seedMessages);
        if (lastStdMessage == null) {
            return true;
        }
        String type = lastStdMessage.getType();
        if (HitlMessage.Type.user.equals(type) || HitlMessage.Type.system.equals(type)) {
            return true;
        }
        return nextRandomDouble() < NEED_INJECT_RANDOM_THRESHOLD;
    }

    protected double nextRandomDouble() {
        return random.nextDouble();
    }

    /**
     * 获取本次请求的提示词载体列表（懒缓存：条件只依赖请求参数，运行期内不变）
     */
    protected List<AiMessageVo> requirePrompts() {
        List<AiMessageVo> ret = this.cachedPrompts;
        if (ret == null) {
            synchronized (this) {
                ret = this.cachedPrompts;
                if (ret == null) {
                    ret = buildPrompts();
                    this.cachedPrompts = ret;
                }
            }
        }
        return ret;
    }

    /**
     * 按模型请求头部的最终顺序构建提示词载体列表
     */
    protected List<AiMessageVo> buildPrompts() {
        List<AiMessageVo> ret = new ArrayList<>();

        // 1. 事实系统使用说明（needInject）
        if (req.isEnableTruth() && needInject) {
            addPrompt(ret, TruthStoreTools.convertSystemPrompt(), AgentEventTypes.ECHO_TRUTH_PROMPT);
        }

        // 2. 工程化规范化指南（needInject）
        if (req.isEnableLoopEngineering() && needInject) {
            addPrompt(ret, LoopEngineeringTools.convertSystemPrompt(), AgentEventTypes.ECHO_LOOP_ENGINEERING);
        }

        // 3. AGENTS.md 注入（needInject）
        if (req.isEnableAgentsMarkdown() && needInject) {
            String content = AgentsPrompt.getAgentsMarkdown();
            if (content != null) {
                content = content.trim();
            }
            addPrompt(ret, content, AgentEventTypes.ECHO_SYSTEM_INJECT);
        }

        // 4. 事实内容注入（不受 needInject 控制）
        if (req.isEnableTruth()) {
            String truthContent = req.getTruthContent();
            if (truthContent != null && !truthContent.isEmpty()) {
                if (!truthContent.startsWith(TRUTH_CONTENT_PREFIX)) {
                    truthContent = TRUTH_CONTENT_PREFIX + truthContent;
                }
                addPrompt(ret, truthContent, AgentEventTypes.ECHO_TRUTH_CONTENT);
            }
        }

        // 5. session record 指南：强化会话记忆（不受 needInject 控制）
        if (req.isEnableTools()
                && req.getSessionRecordsMap() != null
                && !req.getSessionRecordsMap().isEmpty()) {
            addPrompt(ret, SessionRecordTools.getSystemPrompt(req.getSessionRecordsMap()),
                    AgentEventTypes.ECHO_SYSTEM_INJECT);
        }

        return ret;
    }

    protected void addPrompt(List<AiMessageVo> list, String content, String eventType) {
        if (content == null || content.trim().isEmpty()) {
            return;
        }
        list.add(AgentMessageConverter.buildSystemEventVo(eventType, new SystemMessage(content)));
    }
}
