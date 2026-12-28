package i2f.ai.std.agent.hitl.event;

/**
 * HitlAgent 事件类型常量
 * <p>
 * 命名规则：
 * <ul>
 *     <li>回显类：{@code echo_} 前缀</li>
 *     <li>控制类：{@code action_} 前缀</li>
 *     <li>事件值为小写下划线命名（如 {@code echo_tool}、{@code action_run_status}），本模块不依赖外部协议类型</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/14
 * @desc 事件类型常量表
 */
public interface HitlAgentEventType {

    // ///////////////////////////////////////////////
    // 回显类事件（echo_）

    /**
     * 驱动阶段进度文本，data = String
     */
    String ECHO_PROGRESS = "echo_progress";

    /**
     * 系统消息动态注入（技能推荐 / 主动 RAG 等），data = HitlMessage(type=system)
     */
    String ECHO_SYSTEM_INJECT = "echo_system_inject";

    /**
     * 技能清单注入 modelReq，data = HitlMessage(type=system)
     */
    String ECHO_SKILL = "echo_skill";

    /**
     * LRU 动态工具 SYSTEM_PROMPT 注入，data = HitlMessage(type=system)
     */
    String ECHO_DYNAMIC_TOOL = "echo_dynamic_tool";

    /**
     * 模型调用前一步回显的 LRU 工具名列表拷贝（session.lruToolNames：最近调用/动态加载的工具提升到头部，
     * 语义推荐参与保留；框架固定工具仅当调用方预置时才包含），data = List&lt;String&gt;
     */
    String ECHO_LRU_TOOLS = "echo_lru_tools";

    /**
     * 本轮暴露给模型的一个工具定义（逐个发射），data = ToolDefinition
     */
    String DEFINITION_TOOL = "definition_tool";

    /**
     * assistant 消息携带 tool_calls 时逐个发射，data = ToolCallRequest
     */
    String REQUEST_TOOL = "request_tool";

    /**
     * 一次工具调用结果回填历史时（含拒绝/超时/异常/限额占位），data = HitlMessage(type=tool)
     */
    String ECHO_TOOL = "echo_tool";

    /**
     * tool 消息进入 messageList 时，data = HitlMessage(type=tool)
     */
    String TOOL = "tool";

    /**
     * 模型返回的 assistant 消息进入历史时，data = HitlMessage(type=assistant)
     */
    String ASSISTANT = "assistant";

    /**
     * 待投递队列中的消息在安全边界写入历史之前发射（先回显后入列），data = HitlMessage
     */
    String ECHO_INTERJECT = "echo_interject";

    /**
     * 历史回收阶段结束后 recycleMap 非空或发生变化时发射，data = Map&lt;String, String&gt;
     */
    String ECHO_RECYCLE_MAP = "echo_recycle_map";

    /**
     * 模型调用前回显请求载荷（ctx.enableEchoRequestPayload=true 时），data = AiRequest
     */
    String ECHO_REQUEST_PAYLOAD = "echo_request_payload";

    /**
     * 模型流式推理增量（打字机效果），data = AssistantMessageChunk
     * <p>
     * 仅当 model 为 StreamAiModel 时发射：每个携带增量内容的分片发射一次，
     * 包含本次增量的 text / thinking / toolCallRequestList（至少一项非空），
     * 上层 UI 按序追加即可实现打字机效果；完整结果仍以随后的 assistant 事件为准。
     * 注意：仅含 finishReason / usage 的分片不发射该事件。
     */
    String ECHO_ASSISTANT_DELTA = "echo_assistant_delta";

    /**
     * 驱动 / 推理异常，data = String（异常类 + 消息）
     */
    String ECHO_ERROR = "echo_error";

    /**
     * 消耗统计（预留，基座当前不发射）：usage 数据由 AssistantMessage / AssistantMessageChunk 的 usage 字段携带
     */
    String ECHO_USAGE = "echo_usage";

    // ///////////////////////////////////////////////
    // 控制类事件（action_）

    /**
     * runStatus 变更，data = String（新的状态值，见 HitlAgentSession.RunStatus）
     */
    String ACTION_RUN_STATUS = "action_run_status";

    /**
     * 本轮存在需要审批的工具调用，会话在 approval 暂停
     * <p>
     * data = Map&lt;String, Object&gt;：
     * <ul>
     *     <li>toolCalls = List&lt;ToolCallRequest&gt;</li>
     *     <li>approvals = List&lt;HitlToolCallApproval&gt;（预置表：需审批 reject=true，无需审批 reject=false）</li>
     * </ul>
     */
    String ACTION_APPROVAL_REQUIRED = "action_approval_required";

    /**
     * 总结轮完成且历史已重组，data = HitlMessage(type=assistant，总结消息)
     * <p>
     * 默认会话在 summary_done 暂停并随后发射 action_run_status(summary_done)；
     * 开启 enableAutoContinueSummary 时保持 running 并自动继续，不发射 summary_done 状态事件
     */
    String ACTION_SUMMARY_DONE = "action_summary_done";
}
