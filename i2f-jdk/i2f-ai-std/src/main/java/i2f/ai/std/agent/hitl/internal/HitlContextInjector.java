package i2f.ai.std.agent.hitl.internal;

import i2f.ai.std.agent.hitl.*;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.hitl.tools.DynamicToolLoaderTools;
import i2f.ai.std.agent.hitl.tools.RagEmbeddingCache;
import i2f.ai.std.agent.hitl.tools.RecycleTools;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.rag.RagEmbedding;
import i2f.ai.std.rag.RagTools;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.rag.data.RagSearchResultItem;
import i2f.ai.std.rag.impl.InMemoryRagEmbeddingStore;
import i2f.ai.std.skill.SkillDefinition;
import i2f.ai.std.skill.SkillsHelper;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.*;

/**
 * 上下文注入协作组件
 * <p>
 * 负责技能推荐/技能清单注入、工具合并/过滤/LRU 裁剪、主动 RAG 注入以及对应的回显事件发射。
 * 所有注入到 modelReq 的临时系统消息不写入 Session 历史。
 *
 * @author Ice2Faith
 * @date 2026/12/14
 * @desc 技能/工具/RAG 上下文注入
 */
public class HitlContextInjector {

    protected static final List<String> SKILL_FIXED_TOOL_SUFFIXES = Collections.unmodifiableList(Arrays.asList(
            SkillsTools.SKILL_SEARCH,
            SkillsTools.GET_SKILL_DOCUMENT,
            SkillsTools.GET_SKILL_RESOURCE,
            SkillsTools.RUN_SKILL_SCRIPT
    ));

    protected static final List<String> RAG_FIXED_TOOL_SUFFIXES = Collections.unmodifiableList(Arrays.asList(
            RagTools.RAG_SEARCH,
            RagTools.RAG_NEARBY
    ));

    protected static final Set<String> DYNAMIC_LOADER_TOOL_SUFFIXES = DynamicToolLoaderTools.toolNames();
    protected static final Set<String> RECYCLE_TOOL_SUFFIXES = RecycleTools.toolNames();

    protected final HitlAgent agent;

    public HitlContextInjector(HitlAgent agent) {
        this.agent = agent;
    }

    /**
     * 向模型请求注入技能、工具、主动 RAG 上下文，并发射对应回显事件
     */
    public void inject(HitlAgentSession session, AiRequest modelReq) {
        HitlAgentContext ctx = session.getContext();
        // 系统提示词注入，这里是逆序的，先执行的排在后面
        // 为了更好的利用现代LLM的KVCache,因此越稳定的内容，应该越在后面执行
        // 外部额外提示词通常随会话/请求动态变化，最先执行从而排在注入区末尾、最靠近对话消息
        injectPrompt(session, modelReq);
        injectPositiveRag(session, modelReq);
        injectSkills(session, modelReq);
        injectTools(session, modelReq);
    }

    /**
     * 注入外部通过 {@link HitlAgentSession#getPromptInjector()} 提供的额外系统提示词
     */
    protected void injectPrompt(HitlAgentSession session, AiRequest modelReq) {
        HitlPromptInjector injector = session.getPromptInjector();
        if (injector == null) {
            return;
        }
        List<String> prompts = injector.inject(session);
        if (prompts == null || prompts.isEmpty()) {
            return;
        }
        // 逆序插入，保证返回列表中的提示词顺序与最终 system 消息顺序一致
        for (int i = prompts.size() - 1; i >= 0; i--) {
            String content = prompts.get(i);
            if (content == null || content.trim().isEmpty()) {
                continue;
            }
            SystemMessage sysMsg = new SystemMessage(content);
            modelReq.getMessageList().add(0, sysMsg);
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_SYSTEM_INJECT, HitlMessage.fromAiMessage(sysMsg));
        }
    }

    protected void injectSkills(HitlAgentSession session, AiRequest modelReq) {
        HitlAgentContext ctx = session.getContext();
        HitlRuntimeContext runtime = agent.resolveRuntime(session);
        SkillsTools skillsTools = runtime.skillsTools();
        if (!ctx.isEnableSkills() || !ctx.isEnableTools() || skillsTools == null) {
            return;
        }
        // 技能推荐
        recommendSkills(session, modelReq);

        // 技能清单
        List<SkillDefinition> definitions = skillsTools.getSkillDefinitions();
        String content = SkillsHelper.convertSkillDefinitionsAsSystemPrompt(definitions);
        if (content != null && !content.isEmpty()) {
            SystemMessage sysMsg = new SystemMessage(content);
            modelReq.getMessageList().add(0, sysMsg);
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_SKILL, HitlMessage.fromAiMessage(sysMsg));
        }
    }

    protected void injectTools(HitlAgentSession session, AiRequest modelReq) {
        HitlAgentContext ctx = session.getContext();
        if (!ctx.isEnableTools()) {
            return;
        }
        List<ToolDefinition> tools = new ArrayList<>();
        HitlRuntimeContext runtime = agent.resolveRuntime(session);
        ToolManager toolManager = runtime.toolManager();
        if (toolManager != null) {
            List<ToolDefinition> managerTools = toolManager.listTools();
            if (managerTools != null) {
                tools.addAll(managerTools);
            }
        }

        // 过滤工具
        filterTools(tools, session);

        // 逐个发射本轮暴露的工具定义
        for (ToolDefinition tool : tools) {
            if (tool == null) {
                continue;
            }
            HitlEventEmitter.emit(session, HitlAgentEventType.DEFINITION_TOOL, tool);
            modelReq.getToolList().add(tool);
        }

        if (ctx.isEnableLruTools()) {
            SystemMessage sysMsg = new SystemMessage(DynamicToolLoaderTools.SYSTEM_PROMPT);
            modelReq.getMessageList().add(0, sysMsg);
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_DYNAMIC_TOOL, HitlMessage.fromAiMessage(sysMsg));
            // 回显最终暴露的工具名列表（含 LRU 保留工具与框架固定工具）
            List<String> exposedToolNames = new ArrayList<>();
            for (ToolDefinition tool : tools) {
                if (tool == null || tool.getName() == null) {
                    continue;
                }
                exposedToolNames.add(tool.getName());
            }
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_LRU_TOOLS, exposedToolNames);
        }
    }

    protected void injectPositiveRag(HitlAgentSession session, AiRequest modelReq) {
        HitlAgentContext ctx = session.getContext();
        HitlRuntimeContext runtime = agent.resolveRuntime(session);
        RagWorker ragWorker = runtime.ragWorker();
        if (!ctx.isEnableRags() || !ctx.isEnablePositiveRag() || ragWorker == null) {
            return;
        }
        // 仅最后一条标准消息为 user 时才进行主动 RAG 检索
        HitlMessage lastMsg = findLastStdMessage(session.getMessageList());
        if (lastMsg == null || !HitlMessage.Type.user.equals(lastMsg.getType())) {
            return;
        }
        AiMessage aiMsg = lastMsg.toAiMessage();
        if (aiMsg == null || aiMsg.text() == null || aiMsg.text().isEmpty()) {
            return;
        }
        RagTools rag = new RagTools(ragWorker);
        RagTools.RagSearchResult result = rag.rag_search(aiMsg.text(), ctx.getPositiveRagCount());
        List<RagSearchResultItem> results = result == null ? null : result.getResults();
        if (results == null || results.isEmpty()) {
            return;
        }
        // 结果以 SystemMessage 前置注入
        SystemMessage sysMsg = new SystemMessage("search relative documents: \n\n" + runtime.jsonSerializer().serialize(result));
        modelReq.getMessageList().add(0, sysMsg);
        HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_SYSTEM_INJECT, HitlMessage.fromAiMessage(sysMsg));
    }

    /**
     * 技能语义推荐，满足条件时前置 SystemMessage 注入并发射 echo_system_inject
     */
    protected List<String> recommendSkills(HitlAgentSession session, AiRequest modelReq) {
        HitlAgentContext ctx = session.getContext();
        List<String> recommendNames = new ArrayList<>();
        HitlRuntimeContext runtime = agent.resolveRuntime(session);
        SkillsTools skillsTools = runtime.skillsTools();
        RagWorker ragWorker = runtime.ragWorker();
        if (!ctx.isEnableSkills() || skillsTools == null) {
            return recommendNames;
        }
        if (!ctx.isEnableSkillRecommend()) {
            return recommendNames;
        }
        if (ragWorker == null || ragWorker.getModel() == null) {
            return recommendNames;
        }
        List<SkillDefinition> skills = skillsTools.getSkillDefinitions();
        if (skills == null || skills.isEmpty()) {
            return recommendNames;
        }

        String userText = findLastUserText(session.getMessageList());
        if (userText == null) {
            return recommendNames;
        }

        InMemoryRagEmbeddingStore store = new InMemoryRagEmbeddingStore();
        RagEmbeddingCache embeddingCache = runtime.embeddingCache();
        Map<String, SkillDefinition> skillMap = new HashMap<>();
        for (SkillDefinition tool : skills) {
            if (tool == null) {
                continue;
            }
            List<String> tags = new ArrayList<>();
            if (tool.getTags() != null) {
                tags.addAll(tool.getTags());
            }
            String text = tool.getName() + " (" + tags + ") " + " | " + tool.getDescription();
            RagEmbedding embedding = embeddingCache.embed(ragWorker.getModel(), text);
            store.store(embedding);
            skillMap.put(embedding.getId(), tool);
        }

        StringBuilder builder = new StringBuilder();
        builder.append("# 技能推荐\n");
        builder.append("\n");

        RagEmbedding embedding = ragWorker.getModel().embed(userText);
        List<RagEmbedding> list = store.similar(embedding, ctx.getSkillRecommendCount());
        for (RagEmbedding item : list) {
            SkillDefinition def = skillMap.get(item.getId());
            if (def == null) {
                continue;
            }
            builder.append("- 技能名称：").append(def.getName()).append("\n");
            builder.append("\t- 技能描述：").append(def.getDescription()).append("\n");

            if (!recommendNames.contains(def.getName())) {
                recommendNames.add(def.getName());
            }
        }

        SystemMessage sysMsg = new SystemMessage(builder.toString());
        modelReq.getMessageList().add(0, sysMsg);
        HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_SYSTEM_INJECT, HitlMessage.fromAiMessage(sysMsg));

        return recommendNames;
    }

    /**
     * 工具 LRU 过滤与裁剪
     */
    protected void filterTools(List<ToolDefinition> tools, HitlAgentSession session) {
        HitlAgentContext ctx = session.getContext();
        if (session.getLruToolNames() == null) {
            session.setLruToolNames(new ArrayList<>());
        }
        if (!ctx.isEnableLruTools()) {
            return;
        }

        // 工具推荐
        List<String> recommendNames = recommendTools(tools, session);

        // 使用 LinkedHashSet 去重并保持顺序
        LinkedHashSet<String> keepNames = new LinkedHashSet<>();

        // 先添加固定的前几个LRU高频工具
        int keepHeadCount = (int) Math.max(3, ctx.getMaxLruToolsCount() * 0.25);
        int count = 0;
        for (String name : session.getLruToolNames()) {
            if (keepNames.add(name)) {
                count++;
            }
            if (count >= keepHeadCount) {
                break;
            }
        }

        // 再添加推荐的工具
        keepNames.addAll(recommendNames);

        // 最后添加剩下的LRU低频工具
        keepNames.addAll(session.getLruToolNames());

        // 移除超出窗口的尾部工具（单次遍历 O(n)）
        Iterator<String> iterator = keepNames.iterator();
        int keptCount = 0;
        while (iterator.hasNext()) {
            iterator.next();
            if (keptCount >= ctx.getMaxLruToolsCount()) {
                iterator.remove();
            } else {
                keptCount++;
            }
        }

        // 回填工具
        List<ToolDefinition> restoreTools = new ArrayList<>();
        for (ToolDefinition tool : tools) {
            if (tool == null) {
                continue;
            }
            if (keepNames.contains(tool.getName())) {
                restoreTools.add(tool);
                continue;
            }
            // 核心框架工具固定追加
            if (isFixedTool(tool, ctx)) {
                restoreTools.add(tool);
            }
        }

        session.getLruToolNames().clear();
        session.getLruToolNames().addAll(keepNames);
        tools.clear();
        tools.addAll(restoreTools);
    }

    /**
     * 判断是否为核心框架固定暴露的工具（名称后缀匹配）
     */
    protected boolean isFixedTool(ToolDefinition tool, HitlAgentContext ctx) {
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

    protected static boolean endsWithAny(String name, Iterable<String> suffixes) {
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

    protected List<String> recommendTools(List<ToolDefinition> tools, HitlAgentSession session) {
        HitlAgentContext ctx = session.getContext();
        List<String> recommendNames = new ArrayList<>();
        if (!ctx.isEnableLruToolRecommend()) {
            return recommendNames;
        }
        HitlRuntimeContext runtime = agent.resolveRuntime(session);
        RagWorker ragWorker = runtime.ragWorker();
        if (ragWorker == null || ragWorker.getModel() == null) {
            return recommendNames;
        }

        // 只有最后一条标准消息是用户消息，才进行工具推荐
        String userText = findLastUserText(session.getMessageList());
        if (userText == null) {
            return recommendNames;
        }

        InMemoryRagEmbeddingStore store = new InMemoryRagEmbeddingStore();
        Map<String, ToolDefinition> toolMap = new HashMap<>();
        for (ToolDefinition tool : tools) {
            if (tool == null) {
                continue;
            }
            List<String> tags = new ArrayList<>();
            if (tool.getTags() != null) {
                tags.addAll(tool.getTags());
            }
            String text = tool.getName() + " (" + tags + ") " + " | " + tool.getDescription();
            RagEmbedding embedding = runtime.embeddingCache().embed(ragWorker.getModel(), text);
            store.store(embedding);
            toolMap.put(embedding.getId(), tool);
        }

        RagEmbedding embedding = ragWorker.getModel().embed(userText);
        List<RagEmbedding> list = store.similar(embedding, ctx.getLruToolRecommendCount());
        for (RagEmbedding item : list) {
            ToolDefinition def = toolMap.get(item.getId());
            if (def == null) {
                continue;
            }
            if (!recommendNames.contains(def.getName())) {
                recommendNames.add(def.getName());
            }
        }

        return recommendNames;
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
    protected static String findLastUserText(List<HitlMessage> messageList) {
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
