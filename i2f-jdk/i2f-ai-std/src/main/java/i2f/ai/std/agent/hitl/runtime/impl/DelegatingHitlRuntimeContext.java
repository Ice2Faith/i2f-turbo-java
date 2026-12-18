package i2f.ai.std.agent.hitl.runtime.impl;

import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.hitl.tools.RagEmbeddingCache;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.ToolManager;
import i2f.serialize.std.str.json.IJsonSerializer;

import java.util.concurrent.ExecutorService;

/**
 * HitlRuntimeContext 委托包装器（用于部分覆盖）
 * <p>
 * 未显式覆盖的能力全部委托给父上下文；解析规则简单统一：本类字段非空则使用本类的，否则使用父上下文的。
 * 典型用法：创建 Session 后，以 Agent 自身运行时上下文为父上下文，仅覆盖请求级工具管理器或模型，
 * 实现请求级隔离。
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc 运行期依赖上下文委托包装器
 */
public class DelegatingHitlRuntimeContext implements HitlRuntimeContext {

    protected final HitlRuntimeContext parent;

    protected AiModel model;
    protected ToolManager toolManager;
    protected RagWorker ragWorker;
    protected SkillsTools skillsTools;
    protected IJsonSerializer jsonSerializer;
    protected ExecutorService toolPool;
    protected RagEmbeddingCache embeddingCache;

    public DelegatingHitlRuntimeContext(HitlRuntimeContext parent) {
        if (parent == null) {
            throw new IllegalArgumentException("parent runtime context must not be null!");
        }
        this.parent = parent;
    }

    public HitlRuntimeContext getParent() {
        return parent;
    }

    public DelegatingHitlRuntimeContext withModel(AiModel model) {
        this.model = model;
        return this;
    }

    public DelegatingHitlRuntimeContext withToolManager(ToolManager toolManager) {
        this.toolManager = toolManager;
        return this;
    }

    public DelegatingHitlRuntimeContext withRagWorker(RagWorker ragWorker) {
        this.ragWorker = ragWorker;
        return this;
    }

    public DelegatingHitlRuntimeContext withSkillsTools(SkillsTools skillsTools) {
        this.skillsTools = skillsTools;
        return this;
    }

    public DelegatingHitlRuntimeContext withJsonSerializer(IJsonSerializer jsonSerializer) {
        this.jsonSerializer = jsonSerializer;
        return this;
    }

    public DelegatingHitlRuntimeContext withToolPool(ExecutorService toolPool) {
        this.toolPool = toolPool;
        return this;
    }

    public DelegatingHitlRuntimeContext withEmbeddingCache(RagEmbeddingCache embeddingCache) {
        this.embeddingCache = embeddingCache;
        return this;
    }

    @Override
    public AiModel model() {
        return model != null ? model : parent.model();
    }

    @Override
    public ToolManager toolManager() {
        return toolManager != null ? toolManager : parent.toolManager();
    }

    @Override
    public RagWorker ragWorker() {
        return ragWorker != null ? ragWorker : parent.ragWorker();
    }

    @Override
    public SkillsTools skillsTools() {
        return skillsTools != null ? skillsTools : parent.skillsTools();
    }

    @Override
    public IJsonSerializer jsonSerializer() {
        return jsonSerializer != null ? jsonSerializer : parent.jsonSerializer();
    }

    @Override
    public ExecutorService toolPool() {
        return toolPool != null ? toolPool : parent.toolPool();
    }

    @Override
    public RagEmbeddingCache embeddingCache() {
        return embeddingCache != null ? embeddingCache : parent.embeddingCache();
    }
}
