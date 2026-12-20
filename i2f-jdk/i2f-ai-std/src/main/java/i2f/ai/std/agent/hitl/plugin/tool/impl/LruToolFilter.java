package i2f.ai.std.agent.hitl.plugin.tool.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.internal.HitlContextInjector;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.tool.ToolFilter;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.hitl.tools.RagEmbeddingCache;
import i2f.ai.std.rag.RagEmbedding;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.rag.impl.InMemoryRagEmbeddingStore;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.*;

/**
 * 内置插件：工具 LRU 裁剪与语义推荐
 * <p>
 * 对应原 {@code HitlContextInjector.filterTools / recommendTools}，受控制面
 * {@code enableLruTools / maxLruToolsCount / enableLruToolRecommend / lruToolRecommendCount} 控制；
 * 框架固定工具由本插件保底保留，引擎也会基于保护名单做最终兜底。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 内置工具 LRU 过滤插件
 */
public class LruToolFilter implements ToolFilter {
    public static final String PLUGIN_NAME = "builtin:tool:lru-filter";
    public static final int PLUGIN_ORDER = 1000;
    /**
     * LRU 高频工具保底保留数量
     */
    public static final int MIN_LRU_KEEP_HEAD_COUNT = 3;
    /**
     * LRU 高频工具保留比例（相对于 maxLruToolsCount）
     */
    public static final double LRU_KEEP_HEAD_RATIO = 0.25;

    @Override
    public String name() {
        return PLUGIN_NAME;
    }

    @Override
    public int order() {
        return PLUGIN_ORDER;
    }

    @Override
    public boolean enabled(HitlAgentSession session) {
        HitlAgentContext ctx = session == null ? null : session.getContext();
        return ctx != null && ctx.isEnableTools() && ctx.isEnableLruTools();
    }

    @Override
    public List<ToolDefinition> filter(HitlTurnContext ctx, List<ToolDefinition> tools) {
        if (tools == null) {
            return null;
        }
        HitlAgentContext agentContext = ctx == null ? null : ctx.getAgentContext();
        HitlAgentSession session = ctx == null ? null : ctx.getSession();
        if (agentContext == null || session == null) {
            return tools;
        }
        if (session.getLruToolNames() == null) {
            session.setLruToolNames(new ArrayList<>());
        }
        if (!agentContext.isEnableLruTools()) {
            return tools;
        }

        // 工具推荐
        List<String> recommendNames = recommendTools(ctx, tools);

        // 使用 LinkedHashSet 去重并保持顺序
        LinkedHashSet<String> keepNames = new LinkedHashSet<>();

        // 先添加固定的前几个LRU高频工具
        int keepHeadCount = (int) Math.max(MIN_LRU_KEEP_HEAD_COUNT,
                agentContext.getMaxLruToolsCount() * LRU_KEEP_HEAD_RATIO);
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
            if (keptCount >= agentContext.getMaxLruToolsCount()) {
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
            if (HitlContextInjector.isFixedTool(tool, agentContext)) {
                restoreTools.add(tool);
            }
        }

        session.getLruToolNames().clear();
        session.getLruToolNames().addAll(keepNames);
        return restoreTools;
    }

    /**
     * 工具语义推荐：根据最后一条用户消息推荐语义相近的工具名
     */
    protected List<String> recommendTools(HitlTurnContext turn, List<ToolDefinition> tools) {
        List<String> recommendNames = new ArrayList<>();
        HitlAgentContext agentContext = turn == null ? null : turn.getAgentContext();
        HitlAgentSession session = turn == null ? null : turn.getSession();
        HitlRuntimeContext runtime = turn == null ? null : turn.getRuntime();
        if (agentContext == null || session == null || runtime == null) {
            return recommendNames;
        }
        if (!agentContext.isEnableLruToolRecommend()) {
            return recommendNames;
        }
        RagWorker ragWorker = runtime.ragWorker();
        if (ragWorker == null || ragWorker.getModel() == null) {
            return recommendNames;
        }

        // 只有最后一条标准消息是用户消息，才进行工具推荐
        String userText = HitlContextInjector.findLastUserText(session.getMessageList());
        if (userText == null) {
            return recommendNames;
        }

        InMemoryRagEmbeddingStore store = new InMemoryRagEmbeddingStore();
        Map<String, ToolDefinition> toolMap = new HashMap<>();
        RagEmbeddingCache embeddingCache = runtime.embeddingCache();
        for (ToolDefinition tool : tools) {
            if (tool == null) {
                continue;
            }
            List<String> tags = new ArrayList<>();
            if (tool.getTags() != null) {
                tags.addAll(tool.getTags());
            }
            String text = tool.getName() + " (" + tags + ")  | " + tool.getDescription();
            RagEmbedding embedding = embeddingCache.embed(ragWorker.getModel(), text);
            store.store(embedding);
            toolMap.put(embedding.getId(), tool);
        }

        RagEmbedding embedding = ragWorker.getModel().embed(userText);
        List<RagEmbedding> list = store.similar(embedding, agentContext.getLruToolRecommendCount());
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
}
