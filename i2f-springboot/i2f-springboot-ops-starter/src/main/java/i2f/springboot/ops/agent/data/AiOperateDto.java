package i2f.springboot.ops.agent.data;

import i2f.springboot.ops.openai.async.AsyncTaskItem;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Agent 通用操作请求参数（基座消息语义）
 * <p>
 * 字段与旧 ops openai 协议保持一致，仅消息与审批等协议类型替换为基座语义：
 * meta/completion/toolApprovalList/interject/webjsToolResults。
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 通用操作请求 DTO
 */
@Data
@NoArgsConstructor
public class AiOperateDto {
    protected AiMeta meta;
    protected AiCompletionVo completion;
    protected List<AiToolCallApprovalDto> toolApprovalList;
    // 插话
    protected AiMessageVo interject;
    // 本轮请求的动作类型，用于区分轮次语义（例如 summary-history 会话总结轮独占一轮，不插入插话）
    protected String action;
    protected boolean encryptOutput = false;
    protected boolean enableTools = false;
    protected boolean enableSkills = false;
    protected boolean enableRags = false;
    protected boolean enableLruTools = false;
    protected boolean enableEchoRequestPayload = false;
    protected boolean enableMergedSystemMsg = false;
    protected boolean enableFullAccess = false;
    protected boolean enableAgentsMarkdown = false;

    // 回收工具结果
    protected boolean enableRecycleToolMessage = false;
    protected Integer recycleToolMessageLastKeepCount = 10;
    protected Integer recycleToolMessageMinLength = 512;

    // 回收工具参数
    protected boolean enableRecycleToolArgument = false;
    protected Integer recycleToolArgumentLastKeepCount = 10;
    protected Integer recycleToolArgumentMinLength = 512;

    protected List<String> lruToolNames;
    protected Integer lruToolMaxSize;
    protected boolean enableToolRecommendByIntentRecognize;

    protected String md5;
    protected String fileUrl;
    protected boolean parsedText;
    protected boolean enableVisionImage;

    protected boolean enableTruth;
    protected String truthContent;

    protected boolean enableMemories = false;
    protected String memoryBucket;

    protected String ttsContent;

    protected boolean enableLoopEngineering = false;
    protected Map<String, String> sessionRecordsMap = new HashMap<>();
    protected Map<String, String> recycleMap = new HashMap<>();

    protected List<AsyncTaskItem> asyncTasks;

    protected List<AiWebjsToolResult> webjsToolResults;
}
