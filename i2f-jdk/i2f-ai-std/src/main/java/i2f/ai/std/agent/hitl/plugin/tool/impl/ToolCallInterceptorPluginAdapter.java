package i2f.ai.std.agent.hitl.plugin.tool.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.tool.ToolCallAround;
import i2f.ai.std.agent.hitl.plugin.tool.ToolCallChain;
import i2f.ai.std.agent.hitl.tool.HitlToolCallInterceptor;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManagerContract;

/**
 * 旧 API 适配器：控制面 {@link HitlToolCallInterceptor} 转为 {@link ToolCallAround}
 * <p>
 * order 最大，位于自定义 around 最内层（最接近 {@code manager.callTool}），保持旧行为；
 * 每次调用时动态读取 {@code ctx.getToolCallInterceptor()}。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 工具调用拦截器适配插件
 */
public class ToolCallInterceptorPluginAdapter implements ToolCallAround {
    public static final String PLUGIN_NAME = "adapter:tool-call-interceptor";

    @Override
    public String name() {
        return PLUGIN_NAME;
    }

    @Override
    public int order() {
        return Integer.MAX_VALUE;
    }

    @Override
    public boolean enabled(HitlAgentSession session) {
        HitlAgentContext ctx = session == null ? null : session.getContext();
        return ctx != null && ctx.getToolCallInterceptor() != null;
    }

    @Override
    public Object callTool(HitlTurnContext ctx, ToolBaseCallRequest request,
                           ToolManagerContract manager, ToolCallChain next) throws Throwable {
        HitlAgentContext agentContext = ctx == null ? null : ctx.getAgentContext();
        HitlToolCallInterceptor interceptor = agentContext == null ? null : agentContext.getToolCallInterceptor();
        if (interceptor == null) {
            return next.proceed(request);
        }
        return interceptor.callTool(request, manager);
    }
}
