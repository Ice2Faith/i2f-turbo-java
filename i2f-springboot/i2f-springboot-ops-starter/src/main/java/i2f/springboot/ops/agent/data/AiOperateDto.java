package i2f.springboot.ops.agent.data;

import i2f.ai.std.agent.tool.HitlToolCallApproval;
import i2f.ai.std.agent.tool.HitlToolPreCalledResult;
import i2f.springboot.ops.ai.async.AsyncTaskItem;
import i2f.springboot.ops.ai.data.BaseAiOperateDto;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Agent 通用操作请求参数（基座消息语义）
 * <p>
 * 消息与审批等协议类型采用基座语义：meta / completion / toolApprovalList / interject / toolPreCalledResultList。
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 通用操作请求 DTO
 */
@Data
@NoArgsConstructor
public class AiOperateDto extends BaseAiOperateDto {
    /**
     * 对话请求载荷（模型、流式开关、消息列表）
     */
    protected AiCompletionVo completion;
    /**
     * 前端回填的工具审批项列表（直接使用基座 HitlToolCallApproval 语义）
     */
    protected List<HitlToolCallApproval> toolApprovalList;
    /**
     * 运行中插话消息
     */
    protected AiMessageVo interject;
    /**
     * 本轮请求的动作类型，用于区分轮次语义（例如 summary-history 会话总结轮独占一轮，不插入插话）
     */
    protected String action;
    /**
     * 是否加密输出 SSE 事件
     */
    protected boolean encryptOutput = false;
    /**
     * 是否启用工具
     */
    protected boolean enableTools = false;
    /**
     * 是否启用技能
     */
    protected boolean enableSkills = false;
    /**
     * 是否启用 RAG
     */
    protected boolean enableRags = false;
    /**
     * 是否启用 LRU 动态工具裁剪
     */
    protected boolean enableLruTools = false;
    /**
     * 是否回显模型请求载荷（调试用）
     */
    protected boolean enableEchoRequestPayload = false;
    /**
     * 是否合并置顶所有 system 消息
     */
    protected boolean enableMergedSystemMsg = false;
    /**
     * 是否启用委托调用改造（固定 tools + 动态尾部消息，KV Cache 前缀缓存优化）
     * 默认关闭（灰度开关）；开启后若 ToolManager 未注册 invoke_tool，基座自动退化为原行为
     */
    protected boolean enableDelegateCall = false;
    /**
     * 是否注入 AGENTS.md 提示词
     */
    protected boolean enableAgentsMarkdown = false;

    /**
     * 是否回收历史工具结果
     */
    protected boolean enableRecycleToolMessage = false;
    /**
     * 回收工具结果时保留最近条数
     */
    protected Integer recycleToolMessageLastKeepCount = 10;
    /**
     * 触发回收工具结果的最小长度
     */
    protected Integer recycleToolMessageMinLength = 512;

    /**
     * 是否回收工具调用参数
     */
    protected boolean enableRecycleToolArgument = false;
    /**
     * 回收工具参数时保留最近条数
     */
    protected Integer recycleToolArgumentLastKeepCount = 10;
    /**
     * 触发回收工具参数的最小长度
     */
    protected Integer recycleToolArgumentMinLength = 512;

    /**
     * 前端维护的 LRU 工具名列表
     */
    protected List<String> lruToolNames;
    /**
     * 前端配置的 LRU 工具最大数量
     */
    protected Integer lruToolMaxSize;
    /**
     * 是否启用工具/技能意图推荐
     */
    protected boolean enableToolRecommendByIntentRecognize;

    /**
     * 临时文件标识
     */
    protected String md5;
    /**
     * 临时文件访问地址
     */
    protected String fileUrl;
    /**
     * 是否解析上传文件文本
     */
    protected boolean parsedText;
    /**
     * 是否启用视觉图片能力
     */
    protected boolean enableVisionImage;

    /**
     * 是否启用 Truth 关键事实能力
     */
    protected boolean enableTruth;

    /**
     * 是否启用记忆能力
     */
    protected boolean enableMemories = false;
    /**
     * 记忆分桶标识
     */
    protected String memoryBucket;

    /**
     * 待语音合成输出文本
     */
    protected String ttsContent;

    /**
     * 是否启用 LoopEngineering 工程化能力
     */
    protected boolean enableLoopEngineering = false;
    /**
     * 会话记录映射
     */
    protected Map<String, String> sessionRecordsMap = new HashMap<>();
    /**
     * 历史回收引用映射（ref:// 到原始内容）
     */
    protected Map<String, String> recycleMap = new HashMap<>();

    /**
     * 前端异步任务列表
     */
    protected List<AsyncTaskItem> asyncTasks;

    /**
     * 外部预执行工具结果列表（直接使用基座 HitlToolPreCalledResult 语义）
     */
    protected List<HitlToolPreCalledResult> toolPreCalledResultList;

    @Override
    public String extractModel() {
        return completion.getModel();
    }
}
