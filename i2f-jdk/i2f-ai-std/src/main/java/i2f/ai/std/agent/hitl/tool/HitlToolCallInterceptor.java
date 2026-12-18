package i2f.ai.std.agent.hitl.tool;

import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManagerContract;

/**
 * 工具调用拦截器
 * <p>
 * 拦截点是 {@link ToolManagerContract#callTool(ToolBaseCallRequest)}：无论是本地方法工具还是 MCP 等远端工具，
 * 最终都统一经 {@code manager.callTool(request)} 执行，因此在此处拦截即可覆盖全部工具类型；
 * 管理器参数使用 {@link ToolManagerContract} 以扩大拦截器复用范围（如 MCP 工具提供器、自定义管理器）。
 * 实现中需要真正执行工具时委托 {@code manager.callTool(request)}，也可直接返回自定义结果短路调用。
 * 如需访问会话数据面，可在拦截器内通过 {@code ToolCallContextHolder.get(HitlAgent.HOLDER_KEY_SESSION)} 获取，无需额外传参。
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc 工具调用拦截器（拦截 ToolManager.callTool）
 */
@FunctionalInterface
public interface HitlToolCallInterceptor {
    /**
     * 执行工具调用拦截
     *
     * @param request 工具调用请求（id / name / arguments）
     * @param manager 当前会话运行期上下文解析出的工具管理器（{@link ToolManagerContract} 抽象）
     * @return 工具调用结果（执行器会转换为字符串回填 tool 消息）
     * @throws Throwable 抛出异常由执行器捕获并生成错误占位结果，同时计入同参数失败次数
     */
    Object callTool(ToolBaseCallRequest request, ToolManagerContract manager) throws Throwable;
}
