package i2f.ai.std.agent.hitl.runtime.impl;

import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlPluginRegistry;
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

    /**
     * 父上下文，未覆盖的依赖均委托给它
     */
    protected final HitlRuntimeContext parent;

    /**
     * 覆盖的模型实例（非空时优先）
     */
    protected AiModel model;
    /**
     * 覆盖的工具管理器（非空时优先）
     */
    protected ToolManager toolManager;
    /**
     * 覆盖的 RAG 工作器（非空时优先）
     */
    protected RagWorker ragWorker;
    /**
     * 覆盖的技能工具（非空时优先）
     */
    protected SkillsTools skillsTools;
    /**
     * 覆盖的 JSON 序列化器（非空时优先）
     */
    protected IJsonSerializer jsonSerializer;
    /**
     * 覆盖的工具并行执行线程池（非空时优先）
     */
    protected ExecutorService toolPool;
    /**
     * 覆盖的 embedding 缓存（非空时优先）
     */
    protected RagEmbeddingCache embeddingCache;
    /**
     * 追加的插件注册表（非空时与父插件合并，同名后者覆盖前者）
     */
    protected HitlPluginRegistry plugins;

    /**
     * @param parent 父上下文，不能为 null
     * @throws IllegalArgumentException parent 为 null 时抛出
     */
    public DelegatingHitlRuntimeContext(HitlRuntimeContext parent) {
        if (parent == null) {
            throw new IllegalArgumentException("parent runtime context must not be null!");
        }
        this.parent = parent;
    }

    /**
     * @return 父上下文
     */
    public HitlRuntimeContext getParent() {
        return parent;
    }

    /**
     * 覆盖模型实例；传入 null 表示恢复委托父上下文
     *
     * @param model 模型实例
     * @return 当前委托上下文，便于链式调用
     */
    public DelegatingHitlRuntimeContext withModel(AiModel model) {
        this.model = model;
        return this;
    }

    /**
     * 覆盖工具管理器；传入 null 表示恢复委托父上下文
     *
     * @param toolManager 工具管理器
     * @return 当前委托上下文，便于链式调用
     */
    public DelegatingHitlRuntimeContext withToolManager(ToolManager toolManager) {
        this.toolManager = toolManager;
        return this;
    }

    /**
     * 覆盖 RAG 工作器；传入 null 表示恢复委托父上下文
     *
     * @param ragWorker RAG 工作器
     * @return 当前委托上下文，便于链式调用
     */
    public DelegatingHitlRuntimeContext withRagWorker(RagWorker ragWorker) {
        this.ragWorker = ragWorker;
        return this;
    }

    /**
     * 覆盖技能工具；传入 null 表示恢复委托父上下文
     *
     * @param skillsTools 技能工具
     * @return 当前委托上下文，便于链式调用
     */
    public DelegatingHitlRuntimeContext withSkillsTools(SkillsTools skillsTools) {
        this.skillsTools = skillsTools;
        return this;
    }

    /**
     * 覆盖 JSON 序列化器；传入 null 表示恢复委托父上下文
     *
     * @param jsonSerializer JSON 序列化器
     * @return 当前委托上下文，便于链式调用
     */
    public DelegatingHitlRuntimeContext withJsonSerializer(IJsonSerializer jsonSerializer) {
        this.jsonSerializer = jsonSerializer;
        return this;
    }

    /**
     * 覆盖工具并行执行线程池；传入 null 表示恢复委托父上下文
     *
     * @param toolPool 工具线程池
     * @return 当前委托上下文，便于链式调用
     */
    public DelegatingHitlRuntimeContext withToolPool(ExecutorService toolPool) {
        this.toolPool = toolPool;
        return this;
    }

    /**
     * 覆盖 embedding 缓存；传入 null 表示恢复委托父上下文
     *
     * @param embeddingCache embedding 缓存
     * @return 当前委托上下文，便于链式调用
     */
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

    /**
     * 覆盖插件注册表；传入 null 表示恢复委托父上下文
     *
     * @param plugins 插件注册表
     * @return 当前委托上下文，便于链式调用
     */
    public DelegatingHitlRuntimeContext withPlugins(HitlPluginRegistry plugins) {
        this.plugins = plugins;
        return this;
    }

    /**
     * 追加编程式插件；传入 null 或空表示恢复委托父上下文
     *
     * @param plugins 插件列表
     * @return 当前委托上下文，便于链式调用
     */
    public DelegatingHitlRuntimeContext withPlugins(HitlAgentPlugin... plugins) {
        this.plugins = HitlPluginRegistry.of(plugins);
        return this;
    }

    @Override
    public HitlPluginRegistry plugins() {
        if (plugins == null) {
            return parent.plugins();
        }
        // 父插件 + 子追加，同名后者覆盖前者
        return HitlPluginRegistry.merge(parent.plugins(), plugins);
    }
}
