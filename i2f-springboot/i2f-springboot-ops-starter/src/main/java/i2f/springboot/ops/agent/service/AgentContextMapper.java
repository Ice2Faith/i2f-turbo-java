package i2f.springboot.ops.agent.service;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.springboot.ops.agent.data.AgentOperateDto;

/**
 * Agent 请求参数 → HitlAgentContext 映射
 * <p>
 * 对齐旧 OpenAiOpsController 的默认语义：
 * <ul>
 *     <li>历史截断：maxHistoryCount=50（与前端本地截断一致），关闭基座自动总结（由前端动作驱动）</li>
 *     <li>工具回收：默认保留最近 10 条/512 长度，非正数回退默认值（旧控制器语义）</li>
 *     <li>LRU：maxLruToolsCount = 前端 lruToolMaxSize（默认 20）+ 固定工具数</li>
 *     <li>审批：AgentApprovalStrategy 对齐前端 autoApprovalToolTags / enableFullAccess</li>
 *     <li>模型：通过基座 {@code HitlAgentContext.modelFactory} 按会话解析模型（见 {@link AgentModelFactory}）</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc HitlAgentContext 映射器
 */
public class AgentContextMapper {

    /**
     * 历史最大消息数（与前端本地截断保持一致）
     */
    public static final int MAX_HISTORY_COUNT = 50;

    /**
     * 前端 LRU 工具最大数量默认值
     */
    public static final int DEFAULT_LRU_TOOL_MAX_SIZE = 20;

    /**
     * 旧控制器默认的回收保留最近条数
     */
    public static final int DEFAULT_RECYCLE_LAST_KEEP_COUNT = 10;

    /**
     * 旧控制器默认的回收最小长度
     */
    public static final int DEFAULT_RECYCLE_MIN_LENGTH = 512;

    /**
     * 语义推荐工具/技能个数
     */
    public static final int DEFAULT_RECOMMEND_COUNT = 5;

    /**
     * 最大推理次数
     */
    public static final int MAX_INFER_COUNT = 300;

    /**
     * 最大工具调用次数
     */
    public static final int MAX_TOOL_CALL_COUNT = 300;

    private AgentContextMapper() {
    }

    /**
     * 映射为本次请求临时 HitlAgent 的控制面配置
     *
     * @param req            请求参数
     * @param fixedToolCount 预先前置写入 session.lruToolNames 的固定工具数量（用于补偿总暴露上限）
     * @return 新的上下文实例
     */
    public static HitlAgentContext map(AgentOperateDto req, int fixedToolCount) {
        if (req == null) {
            throw new IllegalArgumentException("request must not be null!");
        }
        HitlAgentContext ctx = new HitlAgentContext();

        // 模型工厂：每轮推理由基座 HitlModelInvoker 调用，模型实例缓存在 session.cache（不序列化）
        ctx.setModelFactory(AgentModelFactory.createFactory(req));

        // 工具总开关与并行/顺序策略
        ctx.setEnableTools(req.isEnableTools());
        ctx.setEnableParallelToolCalls(true);
        ctx.setEnableAlignToolCallResultOrder(true);

        // 审批策略
        ctx.setToolCallApprovalStrategy(new AgentApprovalStrategy(
                req.isEnableFullAccess(),
                req.getAutoApprovalToolTags()));

        // 调试回显
        ctx.setEnableEchoRequestPayload(req.isEnableEchoRequestPayload());

        // 合并置顶 system 消息
        ctx.setEnableMergeTopSystemMessage(req.isEnableMergedSystemMsg());

        // 回收工具结果（非正数回退旧默认值）
        ctx.setEnableRecycleToolMessage(req.isEnableRecycleToolMessage());
        ctx.setRecycleToolMessageLastKeepCount(
                normalizePositive(req.getRecycleToolMessageLastKeepCount(), DEFAULT_RECYCLE_LAST_KEEP_COUNT));
        ctx.setRecycleToolMessageMinLength(
                normalizePositive(req.getRecycleToolMessageMinLength(), DEFAULT_RECYCLE_MIN_LENGTH));

        // 回收工具参数
        ctx.setEnableRecycleToolArgument(req.isEnableRecycleToolArgument());
        ctx.setRecycleToolArgumentLastKeepCount(
                normalizePositive(req.getRecycleToolArgumentLastKeepCount(), DEFAULT_RECYCLE_LAST_KEEP_COUNT));
        ctx.setRecycleToolArgumentMinLength(
                normalizePositive(req.getRecycleToolArgumentMinLength(), DEFAULT_RECYCLE_MIN_LENGTH));

        // LRU 工具：前端配置数量 + 固定工具补偿（固定工具前置写入 lruToolNames，避免被裁剪）
        ctx.setEnableLruTools(req.isEnableLruTools());
        int lruMaxSize = normalizePositive(req.getLruToolMaxSize(), DEFAULT_LRU_TOOL_MAX_SIZE);
        ctx.setMaxLruToolsCount(lruMaxSize + Math.max(0, fixedToolCount));
        // 旧前端使用意图识别开关控制工具/技能推荐；基座降级为 embedding 语义推荐（意图识别见 feature.md B-05）
        boolean recommendEnable = req.isEnableToolRecommendByIntentRecognize();
        ctx.setEnableLruToolRecommend(recommendEnable);
        ctx.setLruToolRecommendCount(DEFAULT_RECOMMEND_COUNT);

        // 技能：推荐开关同样受 enableToolRecommendByIntentRecognize 控制（与旧控制器一致）
        ctx.setEnableSkills(req.isEnableSkills());
        ctx.setEnableSkillRecommend(recommendEnable);
        ctx.setSkillRecommendCount(DEFAULT_RECOMMEND_COUNT);

        // RAG：旧控制器未启用主动 RAG
        ctx.setEnableRags(req.isEnableRags());
        ctx.setEnablePositiveRag(false);

        // 历史截断：与前端一致 50；关闭基座自动压缩总结（总结轮由前端 action 驱动）
        ctx.setEnableTruncateHistory(true);
        ctx.setMaxHistoryCount(MAX_HISTORY_COUNT);
        ctx.setEnableSummaryHistory(false);

        // 推理/工具调用上限
        ctx.setMaxInferCount(MAX_INFER_COUNT);
        ctx.setMaxToolCallCount(MAX_TOOL_CALL_COUNT);

        // 结构输出不启用
        ctx.setEnableStructureResult(false);

        return ctx;
    }

    /**
     * 映射为本次请求临时 HitlAgent 的控制面配置（无额外固定工具补偿）
     */
    public static HitlAgentContext map(AgentOperateDto req) {
        return map(req, 0);
    }

    /**
     * 非正数回退默认值
     */
    protected static int normalizePositive(Integer value, int def) {
        if (value == null || value <= 0) {
            return def;
        }
        return value;
    }
}
