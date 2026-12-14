package i2f.ai.std.agent.hitl;

import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.agent.hitl.tool.HitlToolPreCalledResult;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/12/7 10:02
 * @desc
 */
@Data
@NoArgsConstructor
public class HitlAgentContext implements BaseMutator<HitlAgentContext> {

    // 是否合并置顶 system 系统消息
    protected boolean enableMergeTopSystemMessage = false;

    // ///////////////////////////////////////////////
    // 是否开启工具
    protected boolean enableTools = true;

    // 并行工具调用
    protected boolean enableParallelToolCalls = true;

    // 工具调用最大等待超时分钟数
    protected long toolCallMaxWaitTimeoutSeconds = 5 * 60;

    // 工具结果是否需要对应顺序
    protected boolean enableAlignToolCallResultOrder = false;

    // 外部执行工具的结果保存
    protected List<HitlToolPreCalledResult> toolPreCalledResultList;

    // 工具调用的审批
    protected List<HitlToolCallApproval> toolCallApprovalList;

    // 工具审批判断策略
    protected HitlToolCallApprovalStrategy toolCallApprovalStrategy;

    // 回收工具结果
    protected boolean enableRecycleToolMessage = true;
    protected Integer recycleToolMessageLastKeepCount = 20;
    protected Integer recycleToolMessageMinLength = 512;

    // 回收工具参数
    protected boolean enableRecycleToolArgument = true;
    protected Integer recycleToolArgumentLastKeepCount = 20;
    protected Integer recycleToolArgumentMinLength = 512;

    // 回收内容引用
    protected Map<String, String> recycleMap;

    // 动态LRU工具加载与淘汰
    protected boolean enableLruTools = true;
    // LRU的工具个数，这个个数加上框架固定的个数（大概10个）就是总共暴露的工具个数
    protected int maxLruToolsCount = 20;
    // 是否需要根据用户提供提供工具推荐能力，需要配置embedding支持
    protected boolean enableLruToolRecommend = true;
    // 语义相似度推荐的工具个数
    protected int lruToolRecommendCount = 5;
    protected List<String> lruToolNames;

    // ///////////////////////////////////////////////

    // 是否开启技能
    protected boolean enableSkills = true;

    // 是否需要根据用户提供提供技能推荐能力，需要配置embedding支持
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
    // 最大对话轮次
    protected int maxHistoryCount = 30;
    // 是否开启会话总结
    protected boolean enableSummaryHistory = true;


    // ////////////////////////////////////////////

    // 最大上限对话轮次
    protected int maxInferCount = 300;
    // 当前对话轮次
    protected int currentInferCount = 0;

    // 最大工具调用次数
    protected int maxToolCallCount = 300;
    // 当前工具调用次数
    protected int currentToolCallCount = 0;

    // ///////////////////////////////////////////
    // 是否开启结构化输出
    protected boolean enableStructureResult = false;

    // 结构化输出的类型，用于提取 JsonSchema 生成临时工具
    protected Class<?> structureResultType;

    // 结构化输出生成的临时工具
    protected ToolRawDefinition structureResultTool;

    // 结构化输出的临时工具拦截结果
    protected HitlStructureResult structureResult;

    // ////////////////////////////////////////////
    // 用户自定义变量
    protected Object custom;
}
