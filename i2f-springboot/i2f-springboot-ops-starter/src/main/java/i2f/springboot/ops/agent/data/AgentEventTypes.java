package i2f.springboot.ops.agent.data;

/**
 * Agent 模块 SSE 事件类型常量
 * <p>
 * 与旧 ops openai 协议保持事件名兼容，但不再继承 ops/openai 常量，
 * 便于后续稳定后移除 openai 模块。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc Agent 事件类型常量
 */
public interface AgentEventTypes {

    String SYSTEM = "system";

    String USER = "user";

    String ASSISTANT = "assistant";

    String TOOL = "tool";

    String ECHO_TOOL = "echo_tool";

    String REQUEST_TOOL = "request_tool";

    String DEFINITION_TOOL = "definition_tool";

    String ECHO_SKILL = "echo_skill";

    String ECHO_LRU_TOOLS = "echo_lru_tools";

    String ECHO_REQUEST_PAYLOAD = "echo_request_payload";

    String ECHO_DYNAMIC_TOOL = "echo_dynamic_tool";

    String ECHO_LOOP_ENGINEERING = "echo_loop_engineering";

    String ECHO_TRUTH_PROMPT = "echo_truth_prompt";

    String ECHO_TRUTH_CONTENT = "echo_truth_content";

    String ECHO_TRUTH_SYNC = "echo_truth_sync";

    String ECHO_SESSION_RECORDS_MAP = "echo_session_records_map";

    String ECHO_RECYCLE_MAP = "echo_recycle_map";

    String ECHO_TOOL_INTENT_RECOMMEND = "echo_tool_intent_recommend";

    String ECHO_ATTACH_FILES = "echo_attach_files";

    String ECHO_ASYNC_TASKS = "echo_async_tasks";

    String ECHO_PROGRESS = "echo_progress";

    String ECHO_INTERJECT = "echo_interject";

    String ECHO_SYSTEM_INJECT = "echo_system_inject";

    String ECHO_USAGE = "echo_usage";

    // 动作类型：会话总结轮次，该轮独占，插话等其他消息搁置到下一轮
    String ACTION_SUMMARY_HISTORY = "summary-history";

    /**
     * 每轮完整助手消息定稿（data = {assistant, usage}），前端据此定稿当前助手占位并准备下一轮
     */
    String ASSISTANT_DONE = "assistant_done";

    /**
     * 本轮存在需要审批的工具调用，会话暂停（data = {toolCalls, approvals}）
     */
    String ACTION_APPROVAL_REQUIRED = "action_approval_required";

    /**
     * 总结轮完成（当前流程不启用基座总结机制，仅保留协议转发）
     */
    String ACTION_SUMMARY_DONE = "action_summary_done";

    /**
     * 运行状态变化（data = String）
     */
    String ACTION_RUN_STATUS = "action_run_status";

    /**
     * 驱动/推理异常（data = String）
     */
    String ECHO_ERROR = "echo_error";

    /**
     * 流结束标记
     */
    String SSE_DONE = "[DONE]";
}
