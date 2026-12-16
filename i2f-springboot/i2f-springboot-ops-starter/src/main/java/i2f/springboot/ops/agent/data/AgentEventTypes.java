package i2f.springboot.ops.agent.data;

import i2f.springboot.ops.openai.data.message.OpsOpenAiConsts;

/**
 * Agent 模块 SSE 事件类型常量
 * <p>
 * 复用旧 {@link OpsOpenAiConsts} 的全部事件常量，保证前端协议兼容；
 * 仅补充基座新增的扩展事件类型。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc Agent 事件类型常量
 */
public interface AgentEventTypes extends OpsOpenAiConsts {

    /**
     * 每轮完整助手消息定稿（data = {assistant, usage}），前端据此定稿当前助手占位并准备下一轮
     */
    String ASSISTANT_DONE = "assistant_done";

    /**
     * 本轮存在需要审批的工具调用，会话暂停（data = {toolCalls, approvals}）
     */
    String ACTION_APPROVAL_REQUIRED = "action_approval_required";

    /**
     * 总结轮完成（本次流程不启用基座总结机制，仅保留协议兼容）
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
