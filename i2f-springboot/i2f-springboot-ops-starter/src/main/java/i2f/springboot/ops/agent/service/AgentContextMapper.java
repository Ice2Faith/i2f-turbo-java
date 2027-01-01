package i2f.springboot.ops.agent.service;

import i2f.ai.std.agent.HitlAgentContext;
import i2f.ai.std.agent.tool.impl.FullAccessHitlToolCallApprovalStrategy;
import i2f.springboot.ops.agent.data.AgentOperateDto;

/**
 * Agent 请求参数 → HitlAgentContext 映射
 * <p>
 * 默认语义：
 * <ul>
 *     <li>历史截断：maxHistoryCount=50（与前端本地截断一致），关闭基座自动总结（由前端动作驱动）</li>
 *     <li>工具回收：默认保留最近 10 条/512 长度，非正数回退默认值</li>
 *     <li>LRU：maxLruToolsCount = 前端 lruToolMaxSize（默认 20）+ 固定工具数</li>
 *     <li>审批：{@code enableFullAccess=true} 时直接使用基座 {@link FullAccessHitlToolCallApprovalStrategy}，
 *     否则使用 {@link AgentApprovalStrategy} 对齐前端 autoApprovalToolTags</li>
 *     <li>模型：不在控制面配置，由会话运行期上下文 {@code HitlRuntimeContext} 提供
 *     （见 {@link AgentChatService} 会话级委托覆盖与 {@link AgentModelFactory}）</li>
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
     * 默认的回收保留最近条数
     */
    public static final int DEFAULT_RECYCLE_LAST_KEEP_COUNT = 10;

    /**
     * 默认的回收最小长度
     */
    public static final int DEFAULT_RECYCLE_MIN_LENGTH = 512;

    private AgentContextMapper() {
    }

    /**
     * 映射为本次请求的控制面配置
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

        // 工具总开关（并行/对齐顺序等策略使用基座默认值）
        ctx.setEnableTools(req.isEnableTools());

        // 审批策略：全量放行直接复用基座策略，其余按前端自动审批标签判定
        ctx.setToolCallApprovalStrategy(new AgentApprovalStrategy(req.getAutoApprovalToolTags()));

        // 调试回显
        ctx.setEnableEchoRequestPayload(req.isEnableEchoRequestPayload());

        // 合并置顶 system 消息
        ctx.setEnableMergeTopSystemMessage(req.isEnableMergedSystemMsg());

        // 委托调用改造：固定 tools + 动态尾部消息（未注册 invoke_tool 时基座自动退化）
        ctx.setEnableDelegateCall(req.isEnableDelegateCall());

        // 回收工具结果（非正数回退默认值）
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
        // 工具/技能推荐开关由 enableToolRecommendByIntentRecognize 控制，基座使用 embedding 语义推荐
        // 推荐个数使用基座默认值
        boolean recommendEnable = req.isEnableToolRecommendByIntentRecognize();
        ctx.setEnableLruToolRecommend(recommendEnable);

        // 技能：推荐开关同样受 enableToolRecommendByIntentRecognize 控制
        ctx.setEnableSkills(req.isEnableSkills());
        ctx.setEnableSkillRecommend(recommendEnable);

        // RAG：不启用主动 RAG（使用基座默认值）
        ctx.setEnableRags(req.isEnableRags());

        // 历史截断：与前端一致 50；关闭基座自动压缩总结（总结轮由前端 action 驱动）
        // 每请求临时会话无需归档丢弃消息，关闭 historyList 归档以节省内存
        ctx.setEnableKeepHistoryList(false);
        ctx.setMaxHistoryCount(MAX_HISTORY_COUNT);
        ctx.setEnableSummaryHistory(false);

        // 推理/工具调用上限、结构输出开关均使用基座默认值

        return ctx;
    }

    /**
     * 映射为本次请求的控制面配置（无额外固定工具补偿）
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
