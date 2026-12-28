package i2f.ai.std.agent.runtime;

import i2f.ai.std.agent.plugin.HitlPluginRegistry;
import i2f.ai.std.agent.plugin.IHitlPluginRegistry;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.rag.RagEmbeddingCache;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.ToolManager;
import i2f.serialize.std.str.json.IJsonSerializer;

import java.util.concurrent.ExecutorService;

/**
 * HitlAgent 运行期依赖上下文
 * <p>
 * 承载 Agent 运行所需的模型、工具管理器、技能、RAG、JSON 序列化、工具线程池与 embedding 缓存等依赖，
 * 全部为无参获取方法。
 * 解析规则：Session 指定了运行时上下文则优先使用 Session 的（通常为包装/部分覆盖 Agent 自身上下文的委托实现），
 * 否则使用 Agent 自身的运行时上下文。
 * 常用实现：
 * <ul>
 *     <li>{@code DefaultHitlRuntimeContext}：字段式默认实现（默认 Json2Serializer、共享工具线程池、共享 embedding 缓存）</li>
 *     <li>{@code ContextHitlRuntimeContext}：基于 {@code IContext} 按类型解析依赖，未注册时回退默认值</li>
 *     <li>{@code DelegatingHitlRuntimeContext}：委托包装器，非空字段优先，否则委托父上下文</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 运行期依赖上下文
 */
public interface HitlRuntimeContext {

    /**
     * 模型实例
     */
    AiModel model();

    /**
     * 工具管理器
     */
    ToolManager toolManager();

    /**
     * RAG 工作器
     */
    RagWorker ragWorker();

    /**
     * 技能工具
     */
    SkillsTools skillsTools();

    /**
     * JSON 序列化器
     */
    IJsonSerializer jsonSerializer();

    /**
     * 工具并行执行线程池
     */
    ExecutorService toolPool();

    /**
     * 语义推荐 embedding 缓存
     */
    RagEmbeddingCache embeddingCache();

    /**
     * 插件注册表：默认返回空注册表（可由容器 / Agent / Session 编程式提供）
     */
    default IHitlPluginRegistry plugins() {
        return HitlPluginRegistry.EMPTY;
    }
}
