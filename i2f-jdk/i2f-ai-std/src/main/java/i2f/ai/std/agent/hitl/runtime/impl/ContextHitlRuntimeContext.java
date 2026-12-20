package i2f.ai.std.agent.hitl.runtime.impl;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlPluginRegistry;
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

import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * 基于 {@link IContext} 的 HitlRuntimeContext 实现（按类型从容器解析依赖）
 * <p>
 * model / toolManager / ragWorker / skillsTools 通过 {@code context.getBean(类型)} 获取（容器中不存在时返回 null）；
 * jsonSerializer 容器中未注册时回退 {@link Json2Serializer}；
 * embeddingCache 容器中未注册时回退 {@link RagEmbeddingCache#sharedEmbeddingCache()}；
 * toolPool 默认使用 {@link HitlAgent#SHARED_TOOL_POOL}，可显式替换。
 *
 * @author Ice2Faith
 * @date 2026/12/18 14:59
 * @desc 基于容器解析的运行期依赖上下文
 */
@Data
@NoArgsConstructor
public class ContextHitlRuntimeContext implements HitlRuntimeContext {
    /**
     * 依赖容器，默认空容器（未注册任何 Bean）
     */
    protected IContext context = new ListableNamingContext();
    /**
     * 工具并行执行线程池，默认进程级共享 {@link HitlAgent#SHARED_TOOL_POOL}
     */
    protected ExecutorService toolPool = HitlAgent.SHARED_TOOL_POOL;
    /**
     * 容器中未注册 IJsonSerializer 时使用的回退序列化器
     */
    private final IJsonSerializer fallbackJsonSerializer = new Json2Serializer();

    /**
     * @param context 依赖容器，不能为 null
     */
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
        // 容器中未注册时回退默认序列化器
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
        // 容器中未注册时回退进程级共享单例
        return RagEmbeddingCache.sharedEmbeddingCache();
    }

    @Override
    public HitlPluginRegistry plugins() {
        if (context == null) {
            return HitlPluginRegistry.EMPTY;
        }
        List<HitlAgentPlugin> beans = context.getBeans(HitlAgentPlugin.class);
        return HitlPluginRegistry.of(beans);
    }
}
