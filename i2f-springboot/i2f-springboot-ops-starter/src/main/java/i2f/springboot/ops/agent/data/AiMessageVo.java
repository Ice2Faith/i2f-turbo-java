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
 * 对应负载直接复用基座 {@code AiMessage} 子类。
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 前端消息载体
 */
@Data
@NoArgsConstructor
public class AiMessageVo implements BaseMutator<AiMessageVo> {
    /**
     * 消息角色或回显事件类型
     */
    protected String type;
    /**
     * 系统消息负载
     */
    protected SystemMessage system;
    /**
     * 用户消息负载
     */
    protected UserMessage user;
    /**
     * 助手消息负载
     */
    protected AssistantMessage assistant;
    /**
     * 工具结果消息负载
     */
    protected ToolMessage tool;
    /**
     * 工具结果回显负载（{@code echo_tool} 事件）
     */
    protected AiEchoToolMessage echo_tool;
    /**
     * 工具调用请求回显负载（{@code request_tool} 事件）
     */
    protected AiRequestToolMessage request_tool;
    /**
     * 技能清单注入负载（{@code echo_skill} 事件）
     */
    protected SystemMessage echo_skill;
    /**
     * 动态工具提示注入负载（{@code echo_dynamic_tool} 事件）
     */
    protected SystemMessage echo_dynamic_tool;
    /**
     * LoopEngineering 指南注入负载（{@code echo_loop_engineering} 事件）
     */
    protected SystemMessage echo_loop_engineering;
    /**
     * TruthStore 使用说明注入负载（{@code echo_truth_prompt} 事件）
     */
    protected SystemMessage echo_truth_prompt;
    /**
     * Truth 关键事实内容注入负载（{@code echo_truth_content} 事件）
     */
    protected SystemMessage echo_truth_content;
    /**
     * Truth 内容同步负载（{@code echo_truth_sync} 事件）
     */
    protected SystemMessage echo_truth_sync;
    /**
     * 工具意图推荐注入负载（{@code echo_tool_intent_recommend} 事件）
     */
    protected SystemMessage echo_tool_intent_recommend;
    /**
     * 工具附件提示负载（{@code echo_attach_files} 事件）
     */
    protected SystemMessage echo_attach_files;
    /**
     * 系统消息注入负载（{@code echo_system_inject} 事件）
     */
    protected SystemMessage echo_system_inject;
    /**
     * 附件列表（{@code echo_attach_files} / {@code user} 事件）
     */
    protected List<TmpFileTools.UploadTmpFileMetadata> attachFiles;
    /**
     * 异步任务提示负载（{@code echo_async_tasks} 事件）
     */
    protected SystemMessage echo_async_tasks;
    /**
     * 异步任务列表（{@code echo_async_tasks} 事件）
     */
    protected List<AsyncTaskItem> asyncTasks;
}
