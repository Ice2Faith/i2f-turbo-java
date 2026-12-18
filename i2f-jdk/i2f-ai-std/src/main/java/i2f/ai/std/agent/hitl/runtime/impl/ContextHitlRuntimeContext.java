package i2f.ai.std.agent.hitl.runtime.impl;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.hitl.tools.RagEmbeddingCache;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.ToolManager;
import i2f.context.impl.ListableNamingContext;
import i2f.context.std.IContext;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.concurrent.ExecutorService;

/**
 * @author Ice2Faith
 * @date 2026/12/18 14:59
 * @desc
 */
@Data
@NoArgsConstructor
public class ContextHitlRuntimeContext implements HitlRuntimeContext {
    protected IContext context = new ListableNamingContext();
    protected ExecutorService toolPool = HitlAgent.SHARED_TOOL_POOL;
    private final IJsonSerializer fallbackJsonSerializer = new Json2Serializer();

    public ContextHitlRuntimeContext(IContext context) {
        this.context = context;
    }

    @Override
    public AiModel model() {
        return context.getBean(AiModel.class);
    }

    @Override
    public ToolManager toolManager() {
        return context.getBean(ToolManager.class);
    }

    @Override
    public RagWorker ragWorker() {
        return context.getBean(RagWorker.class);
    }

    @Override
    public SkillsTools skillsTools() {
        return context.getBean(SkillsTools.class);
    }

    @Override
    public IJsonSerializer jsonSerializer() {
        IJsonSerializer ret = context.getBean(IJsonSerializer.class);
        if (ret != null) {
            return ret;
        }
        return fallbackJsonSerializer;
    }

    @Override
    public ExecutorService toolPool() {
        return toolPool;
    }

    @Override
    public RagEmbeddingCache embeddingCache() {
        RagEmbeddingCache cache = context.getBean(RagEmbeddingCache.class);
        if (cache != null) {
            return cache;
        }
        return RagEmbeddingCache.sharedEmbeddingCache();
    }
}
