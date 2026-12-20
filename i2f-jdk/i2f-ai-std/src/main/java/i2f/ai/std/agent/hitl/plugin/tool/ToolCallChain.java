package i2f.ai.std.agent.hitl.plugin.tool;

import i2f.ai.std.tool.ToolBaseCallRequest;

/**
 * 工具调用责任链
 * <p>
 * 由引擎构建，沿着已排序的 {@link ToolCallAround} 链传递，终点为 {@code manager.callTool(request)}。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 工具调用责任链
 */
@FunctionalInterface
public interface ToolCallChain {

    /**
     * 继续执行链中的下一个环节
     *
     * @param request 工具调用请求（可被改写）
     * @return 工具调用结果
     */
    Object proceed(ToolBaseCallRequest request) throws Throwable;
}
