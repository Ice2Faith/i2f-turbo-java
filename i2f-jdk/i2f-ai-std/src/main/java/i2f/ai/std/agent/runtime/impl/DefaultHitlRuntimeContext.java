package i2f.ai.std.agent.runtime.impl;

import i2f.ai.std.agent.HitlAgent;
import i2f.ai.std.agent.plugin.HitlPluginRegistry;
import i2f.ai.std.agent.plugin.IHitlPluginRegistry;
import i2f.ai.std.agent.runtime.HitlRuntimeContext;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.rag.RagEmbeddingCache;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.ToolManager;
import i2f.mutator.BaseMutator;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.concurrent.ExecutorService;

/**
 * HitlRuntimeContext 默认实现
 * <p>
 * 默认值：jsonSerializer 为 {@link Json2Serializer}，toolPool 为进程级共享工具线程池
 * {@link HitlAgent#SHARED_TOOL_POOL}，embeddingCache 为 null 时回退进程级共享单例
 * {@link RagEmbeddingCache#sharedEmbeddingCache()}（启用后台刷盘线程）。
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc 运行期依赖上下文默认实现
 */
@Data
@NoArgsConstructor
public class DefaultHitlRuntimeContext implements HitlRuntimeContext, BaseMutator<DefaultHitlRuntimeContext> {

    /**
     * 模型实例
     */
    protected AiModel model;
    /**
     * 工具管理器
     */
    protected ToolManager toolManager;
    /**
     * RAG 工作器
     */
    protected RagWorker ragWorker;
    /**
     * 技能工具
     */
    protected SkillsTools skillsTools;
    /**
     * JSON 序列化器（默认 {@link Json2Serializer}）
     */
    protected IJsonSerializer jsonSerializer = new Json2Serializer();
    /**
     * 工具并行执行线程池（默认进程级共享 {@link HitlAgent#SHARED_TOOL_POOL}）
     */
    protected ExecutorService toolPool = HitlAgent.SHARED_TOOL_POOL;

    /**
     * 语义推荐 embedding 缓存：可外部注入；为 null 时使用懒创建进程级共享单例
     */
    protected RagEmbeddingCache embeddingCache;

    /**
     * 插件注册表（默认为空，可由容器 / Agent / Session 编程式提供）
     */
    protected IHitlPluginRegistry plugins = HitlPluginRegistry.EMPTY;

    @Override
    public AiModel model() {
        return this.model;
    }

    @Override
    public ToolManager toolManager() {
        return this.toolManager;
    }

    @Override
    public RagWorker ragWorker() {
        return this.ragWorker;
    }

    @Override
    public SkillsTools skillsTools() {
        return this.skillsTools;
    }

    @Override
    public IJsonSerializer jsonSerializer() {
        return this.jsonSerializer;
    }

    @Override
    public ExecutorService toolPool() {
        return this.toolPool;
    }

    /**
     * 获取 embedding 缓存：优先使用注入实例，否则回退进程级共享单例
     * （{@link RagEmbeddingCache#sharedEmbeddingCache()}，启用后台刷盘线程）
     */
    @Override
    public RagEmbeddingCache embeddingCache() {
        if (this.embeddingCache != null) {
            return this.embeddingCache;
        }
        return RagEmbeddingCache.sharedEmbeddingCache();
    }

    @Override
    public IHitlPluginRegistry plugins() {
        return this.plugins == null ? HitlPluginRegistry.EMPTY : this.plugins;
    }
}
