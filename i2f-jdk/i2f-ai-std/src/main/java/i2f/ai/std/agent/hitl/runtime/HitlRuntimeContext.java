package i2f.ai.std.agent.hitl.runtime;

import i2f.ai.std.agent.hitl.tools.RagEmbeddingCache;
import i2f.ai.std.model.AiModel;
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
}
