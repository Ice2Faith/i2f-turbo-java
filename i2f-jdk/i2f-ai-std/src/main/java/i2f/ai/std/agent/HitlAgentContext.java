package i2f.ai.std.agent;

import i2f.ai.std.agent.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.agent.tool.HitlToolCallInterceptor;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

/**
 * HitlAgent 控制面（配置 / 开关 / 策略 / 限额阈值）
 * <p>
 * 仅承载会话创建时注入的配置项，运行时可变状态全部在 {@link HitlAgentSession} 数据面中。
 *
 * @author Ice2Faith
 * @date 2026/12/7 10:02
 * @desc 控制面配置
 */
@Data
@NoArgsConstructor
public class HitlAgentContext implements BaseMutator<HitlAgentContext> {

    // 是否合并置顶 system 系统消息
    protected boolean enableMergeTopSystemMessage = false;

    // 中断开关：驱动运行中被置为 true 时，在下一次检查点退出并触发 interrupted 状态事件
    // 使用 volatile 保证跨线程可见性；每次驱动接口调用前由 HitlAgent 自动重置为 false
    protected volatile boolean interrupt = false;

    // ///////////////////////////////////////////////
    // 是否开启工具
    protected boolean enableTools = true;

    // 并行工具调用
    protected boolean enableParallelToolCalls = true;

    // 工具调用最大等待超时秒数
    protected long toolCallMaxWaitTimeoutSeconds = 5 * 60;

    // 工具结果是否需要对齐调用顺序（默认对齐，保证事件顺序与消息顺序一致）
    protected boolean enableAlignToolCallResultOrder = true;

    // 工具审批判断策略
    protected HitlToolCallApprovalStrategy toolCallApprovalStrategy;

    // 工具调用拦截器：直接拦截 ToolManager.callTool（本地工具与 MCP 工具统一入口）；为 null 时直接调用 manager.callTool
    protected HitlToolCallInterceptor toolCallInterceptor;

    // 单工具调用次数上限（<=0 不限制）
    protected int maxSingleToolCallCount = 20;

    // 单工具同参数失败次数上限（<=0 不限制）
    protected int maxSingleToolSameArgumentFailureCount = 3;

    // 是否回显模型请求载荷（调试用）
    protected boolean enableEchoRequestPayload = false;

    // 回收工具结果
    protected boolean enableRecycleToolMessage = true;
    protected Integer recycleToolMessageLastKeepCount = 20;
    protected Integer recycleToolMessageMinLength = 512;

    // 回收工具参数
    protected boolean enableRecycleToolArgument = true;
    protected Integer recycleToolArgumentLastKeepCount = 20;
    protected Integer recycleToolArgumentMinLength = 512;

    // 动态LRU工具加载与淘汰
    protected boolean enableLruTools = true;
    // LRU的工具个数，这个个数加上框架固定的个数（大概10个）就是总共暴露的工具个数
    protected int maxLruToolsCount = 20;
    // 是否需要根据用户输入提供工具推荐能力，需要配置embedding支持
    protected boolean enableLruToolRecommend = true;
    // 语义相似度推荐的工具个数
    protected int lruToolRecommendCount = 5;

    // ///////////////////////////////////////////////

    // 是否开启技能
    protected boolean enableSkills = true;

    // 是否需要根据用户输入提供技能推荐能力，需要配置embedding支持
    protected boolean enableSkillRecommend = true;
    // 语义相似度推荐的技能个数
    protected int skillRecommendCount = 5;

    // ///////////////////////////////////////////////

    // 是否开启 RAG 知识库
    protected boolean enableRags = true;

    // 是否开启主动提取 RAG 知识库文档
    protected boolean enablePositiveRag = false;
    protected int positiveRagCount = 3;

    // /////////////////////////////////////////////

    // 是否开启会话截断
    protected boolean enableTruncateHistory = true;
    // 是否保留历史归档列表 historyList（关闭后截断/总结丢弃的消息不再归档，可节省内存，适用于自动化场景）
    protected boolean enableKeepHistoryList = true;
    // 最大对话轮次
    protected int maxHistoryCount = 30;
    // 是否开启会话总结
    protected boolean enableSummaryHistory = true;
    // 是否在会话总结完成后自动继续运行（默认 false：暂停在 summary_done 等待外部 resume）
    // 适用于自动化场景；线程中断与工具审批暂停仍然生效
    protected boolean enableAutoContinueSummary = false;

    // ////////////////////////////////////////////

    // 最大上限对话轮次
    protected int maxInferCount = 300;

    // 最大工具调用次数
    protected int maxToolCallCount = 300;

    // ///////////////////////////////////////////
    // 是否开启结构化输出
    protected boolean enableStructureResult = false;

    // 结构化输出的类型，用于提取 JsonSchema 生成临时工具
    protected Type structureResultType;

    // ///////////////////////////////////////////
    // 用户自定义变量
    protected Object custom;

    // ///////////////////////////////////////////
    // 委托调用改造：固定 tools + 动态尾部消息
    // 是否启用委托工具调用改造（固定 tools + 动态尾部消息）
    // 默认开启；设为 false 用于与旧行为做对比验证
    // 注意：即使开启，若 ToolManager 未注册 invoke_tool 工具，运行时自动退化为原行为
    protected boolean enableDelegateCall = true;

    // 额外固定工具名（除框架保护工具、invoke_tool、结构化结果工具之外）
    // 配置的工具必须真实存在于 ToolManager，否则无效果
    // 注意：仅在 enableDelegateCall=true 时生效，开关关闭时该配置完全无效
    protected List<String> delegateFixedToolNames = new ArrayList<>();
}
