package i2f.ai.std.agent.hitl.plugin.tool;

import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManagerContract;

/**
 * 工具调用环绕插件（around 链）
 * <p>
 * 包裹 ToolManager.callTool，order 越小越靠外层；终点为 manager.callTool(request)。
 * 审批拒绝、单工具限额、同参数失败熔断、预执行结果与结构化临时工具等判定仍由执行器在进入调用链之前完成。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 工具调用环绕插件
 */
public interface ToolCallAround extends HitlAgentPlugin {

    /**
     * 环绕工具调用
     *
     * @param ctx     本轮推理上下文
     * @param request 工具调用请求
     * @param manager 当前会话运行期上下文解析出的工具管理器
     * @param next    链中的下一个环节
     * @return 工具调用结果
     */
    Object callTool(HitlTurnContext ctx, ToolBaseCallRequest request,
                    ToolManagerContract manager, ToolCallChain next) throws Throwable;
}
