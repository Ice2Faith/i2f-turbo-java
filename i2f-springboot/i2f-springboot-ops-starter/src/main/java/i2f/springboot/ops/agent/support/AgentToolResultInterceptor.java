package i2f.springboot.ops.agent.support;

import i2f.ai.std.agent.hitl.tool.HitlToolCallInterceptor;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManagerContract;
import i2f.springboot.ops.agent.service.AgentActiveRun;
import i2f.springboot.ops.openai.async.AsyncTaskMessage;
import i2f.springboot.ops.openai.tool.impl.TmpFileTools;

/**
 * Agent 工具调用结果拦截器（基座 {@link HitlToolCallInterceptor} 实现）
 * <p>
 * 每个 /stream 请求创建一个实例并通过控制面 {@code HitlAgentContext#setToolCallInterceptor}
 * 挂接，由基座工具执行器在调用 {@code manager.callTool} 前后统一拦截（本地工具与 MCP 工具均覆盖）。
 * <p>
 * 适配内容：拦截工具特殊返回值 {@link TmpFileTools.FileAttachMessage}、{@link AsyncTaskMessage}，
 * 收集到 {@link AgentActiveRun}（工具线程共享，容器线程安全），并返回其 content 作为工具结果文本。
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 工具调用结果拦截器
 */
public class AgentToolResultInterceptor implements HitlToolCallInterceptor {

    /**
     * 本次请求运行期上下文（用于收集工具返回的附件/异步任务消息）
     */
    protected final AgentActiveRun run;

    /**
     * 创建拦截器
     *
     * @param run 本次请求运行期上下文（为 null 时仅透传结果文本，不收集消息）
     */
    public AgentToolResultInterceptor(AgentActiveRun run) {
        this.run = run;
    }

    /**
     * 委托 {@link ToolManagerContract#callTool} 执行工具并拦截特殊返回值
     *
     * @param request 工具调用请求
     * @param manager 工具管理器
     * @return 工具执行结果（特殊返回值替换为其 content 文本）
     * @throws Throwable 工具执行或拦截过程中抛出的异常
     */
    @Override
    public Object callTool(ToolBaseCallRequest request, ToolManagerContract manager) throws Throwable {
        Object ret = manager.callTool(request);
        return interceptResult(ret);
    }

    /**
     * 拦截工具特殊返回值：收集附件/异步任务消息，并返回其 content 作为工具结果
     */
    protected Object interceptResult(Object ret) {
        if (ret instanceof TmpFileTools.FileAttachMessage) {
            TmpFileTools.FileAttachMessage msg = (TmpFileTools.FileAttachMessage) ret;
            if (run != null) {
                run.getToolFileMessages().add(msg);
            }
            return msg.getContent();
        }
        if (ret instanceof AsyncTaskMessage) {
            AsyncTaskMessage msg = (AsyncTaskMessage) ret;
            if (run != null) {
                run.getAsyncTaskMessages().add(msg);
            }
            return msg.getContent();
        }
        return ret;
    }
}
