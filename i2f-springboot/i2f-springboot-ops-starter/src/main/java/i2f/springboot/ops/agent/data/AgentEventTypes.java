package i2f.springboot.ops.agent.data;

/**
 * Agent 模块 SSE 事件类型常量
 * <p>
 * 汇总 ops agent 前后端 SSE 协议的全部事件名，事件值采用小写下划线命名，本接口自包含全部常量，不依赖外部常量接口。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc Agent 事件类型常量
 */
public interface AgentEventTypes {

    /**
     * 系统消息事件
     */
    String SYSTEM = "system";

    /**
     * 用户消息事件
     */
    String USER = "user";

    /**
     * 助手流式分片 / 完整消息事件（data 为 AssistantMessageChunk 或 AssistantMessage）
     */
    String ASSISTANT = "assistant";

    /**
     * 工具结果消息入历史事件（data 为 ToolMessage）
     */
    String TOOL = "tool";

    /**
     * 工具调用结果回显事件（data 为 AiEchoToolMessage）
     */
    String ECHO_TOOL = "echo_tool";

    /**
     * 模型工具调用请求回显事件（data 为 AiRequestToolMessage）
     */
    String REQUEST_TOOL = "request_tool";

    /**
     * 本轮暴露给模型的工具定义回显事件（data 为 AiToolDefinitionDto）
     */
    String DEFINITION_TOOL = "definition_tool";

    /**
     * 技能清单注入回显事件
     */
    String ECHO_SKILL = "echo_skill";

    /**
     * LRU 裁剪后最终暴露的工具名列表回显事件
     */
    String ECHO_LRU_TOOLS = "echo_lru_tools";

    /**
     * 模型请求载荷回显事件（调试用）
     */
    String ECHO_REQUEST_PAYLOAD = "echo_request_payload";

    /**
     * 动态工具提示注入回显事件
     */
    String ECHO_DYNAMIC_TOOL = "echo_dynamic_tool";

    /**
     * LoopEngineering 工程化指南注入回显事件
     */
    String ECHO_LOOP_ENGINEERING = "echo_loop_engineering";

    /**
     * TruthStore 使用说明注入回显事件
     */
    String ECHO_TRUTH_PROMPT = "echo_truth_prompt";

    /**
     * Truth 关键事实内容注入回显事件
     */
    String ECHO_TRUTH_CONTENT = "echo_truth_content";

    /**
     * 收尾阶段 Truth 内容同步回显事件
     */
    String ECHO_TRUTH_SYNC = "echo_truth_sync";

    /**
     * 收尾阶段会话记录映射同步事件
     */
    String ECHO_SESSION_RECORDS_MAP = "echo_session_records_map";

    /**
     * 历史回收映射同步事件
     */
    String ECHO_RECYCLE_MAP = "echo_recycle_map";

    /**
     * 工具意图推荐注入回显事件
     */
    String ECHO_TOOL_INTENT_RECOMMEND = "echo_tool_intent_recommend";

    /**
     * 收尾阶段工具附件回显事件
     */
    String ECHO_ATTACH_FILES = "echo_attach_files";

    /**
     * 收尾阶段异步任务回显事件
     */
    String ECHO_ASYNC_TASKS = "echo_async_tasks";

    /**
     * 驱动阶段进度文本回显事件
     */
    String ECHO_PROGRESS = "echo_progress";

    /**
     * 插话消息回显事件
     */
    String ECHO_INTERJECT = "echo_interject";

    /**
     * 系统消息注入回显事件（技能推荐 / 主动 RAG / AGENTS.md / SessionRecord 指南等）
     */
    String ECHO_SYSTEM_INJECT = "echo_system_inject";

    /**
     * 消耗统计回显事件
     */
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
