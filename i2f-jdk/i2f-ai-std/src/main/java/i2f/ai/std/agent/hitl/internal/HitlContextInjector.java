package i2f.ai.std.agent.hitl.internal;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.rag.RagTools;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tools.core.DynamicToolLoaderTools;
import i2f.ai.std.tools.core.RecycleTools;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * 上下文注入协作组件（兼容门面）
 * <p>
 * 原注入逻辑已迁移到插件管线：提示词由 PromptContributor 按槽位统一装配，
 * 工具由 ToolContributor / ToolFilter 链生成并由引擎叠加保护名单；
 * 本类保留类与公开静态工具方法（调用方仍可使用），{@link #inject} 委托引擎实现。
 *
 * @author Ice2Faith
 * @date 2026/12/14
 * @desc 技能/工具/RAG 上下文注入
 */
public class HitlContextInjector {

    protected static final List<String> SKILL_FIXED_TOOL_SUFFIXES = Collections.unmodifiableList(Arrays.asList(
            SkillsTools.SKILL_SEARCH
            , SkillsTools.GET_SKILL_DOCUMENT
            // 下面的，没有必要一开始就暴露，模型根据自身需要，查找加载就行
            // , SkillsTools.GET_SKILL_RESOURCE
            // , SkillsTools.RUN_SKILL_SCRIPT
    ));

    protected static final List<String> RAG_FIXED_TOOL_SUFFIXES = Collections.unmodifiableList(Arrays.asList(
            RagTools.RAG_SEARCH
            , RagTools.RAG_NEARBY
    ));

    protected static final List<String> DYNAMIC_LOADER_TOOL_SUFFIXES = Collections.unmodifiableList(Arrays.asList(
            DynamicToolLoaderTools.NAME_SEARCH_TOOLS
            , DynamicToolLoaderTools.NAME_LOAD_TOOLS
            // 下面的，没有必要一开始就暴露，模型根据自身需要，查找加载就行
            // ,DynamicToolLoaderTools.NAME_LIST_PROVIDER
            // ,DynamicToolLoaderTools.NAME_LIST_TOOLS
    ));
    protected static final Set<String> RECYCLE_TOOL_SUFFIXES = RecycleTools.toolNames();

    protected final HitlAgent agent;

    public HitlContextInjector(HitlAgent agent) {
        this.agent = agent;
    }

    /**
     * 向模型请求注入提示词与工具上下文（委托引擎插件管线装配），并发射对应回显事件
     * <p>
     * 注意：不包含 {@code echo_lru_tools}（由推理轮在工具调用完成之后、模型调用之前统一发射）
     */
    public void inject(HitlAgentSession session, AiRequest modelReq) {
        agent.injectContext(session, modelReq);
    }

    /**
     * 判断是否为核心框架固定暴露的工具（名称后缀匹配）
     */
    public static boolean isFixedTool(ToolDefinition tool, HitlAgentContext ctx) {
        if (tool == null || ctx == null) {
            return false;
        }
        String name = tool.getName();
        if (name == null) {
            return false;
        }
        if (ctx.isEnableLruTools() && endsWithAny(name, DYNAMIC_LOADER_TOOL_SUFFIXES)) {
            return true;
        }
        if (ctx.isEnableSkills() && endsWithAny(name, SKILL_FIXED_TOOL_SUFFIXES)) {
            return true;
        }
        if (ctx.isEnableRags() && endsWithAny(name, RAG_FIXED_TOOL_SUFFIXES)) {
            return true;
        }
        if ((ctx.isEnableRecycleToolArgument() || ctx.isEnableRecycleToolMessage())
                && endsWithAny(name, RECYCLE_TOOL_SUFFIXES)) {
            return true;
        }
        return false;
    }

    public static boolean endsWithAny(String name, Iterable<String> suffixes) {
        if (name == null || suffixes == null) {
            return false;
        }
        for (String suffix : suffixes) {
            if (suffix != null && name.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 查找最后一条标准类型消息（跳过 summary 等非标准消息）
     */
    public static HitlMessage findLastStdMessage(List<HitlMessage> messageList) {
        if (messageList == null || messageList.isEmpty()) {
            return null;
        }
        for (int i = messageList.size() - 1; i >= 0; i--) {
            HitlMessage item = messageList.get(i);
            if (item == null) {
                continue;
            }
            if (HitlHistoryCompactor.isStdType(item.getType())) {
                return item;
            }
        }
        return null;
    }

    /**
     * 最后一条标准消息为 user 时返回其文本，否则返回 null
     */
    public static String findLastUserText(List<HitlMessage> messageList) {
        HitlMessage lastMsg = findLastStdMessage(messageList);
        if (lastMsg == null || !HitlMessage.Type.user.equals(lastMsg.getType())) {
            return null;
        }
        AiMessage aiMsg = lastMsg.toAiMessage();
        if (aiMsg == null) {
            return null;
        }
        return aiMsg.text();
    }

}
