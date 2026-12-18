package i2f.springboot.ops.agent.data;

import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.mutator.BaseMutator;
import i2f.springboot.ops.openai.async.AsyncTaskItem;
import i2f.springboot.ops.openai.tool.impl.TmpFileTools;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Agent 前端消息载体（基座消息语义）
 * <p>
 * {@code type} 标识消息角色或回显事件类型（如 user/system/assistant/tool/echo_tool 等），
 * 对应负载直接复用基座 {@code AiMessage} 子类，不再持有 OpenAI 协议消息结构。
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 前端消息载体
 */
@Data
@NoArgsConstructor
public class AiMessageVo implements BaseMutator<AiMessageVo> {
    protected String type;
    protected SystemMessage system;
    protected UserMessage user;
    protected AssistantMessage assistant;
    protected ToolMessage tool;
    protected AiEchoToolMessage echo_tool;
    protected AiRequestToolMessage request_tool;
    protected SystemMessage echo_skill;
    protected SystemMessage echo_dynamic_tool;
    protected SystemMessage echo_loop_engineering;
    protected SystemMessage echo_truth_prompt;
    protected SystemMessage echo_truth_content;
    protected SystemMessage echo_truth_sync;
    protected SystemMessage echo_tool_intent_recommend;
    protected SystemMessage echo_attach_files;
    protected SystemMessage echo_system_inject;
    protected List<TmpFileTools.UploadTmpFileMetadata> attachFiles;
    protected SystemMessage echo_async_tasks;
    protected List<AsyncTaskItem> asyncTasks;
}
