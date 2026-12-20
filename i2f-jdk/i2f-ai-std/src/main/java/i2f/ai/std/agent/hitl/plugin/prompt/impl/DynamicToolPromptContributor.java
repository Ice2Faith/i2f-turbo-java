package i2f.ai.std.agent.hitl.plugin.prompt.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSection;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSlot;
import i2f.ai.std.agent.hitl.tools.DynamicToolLoaderTools;

import java.util.Collections;
import java.util.List;

/**
 * 内置插件：动态工具加载提示词注入
 * <p>
 * 对应原 {@code HitlContextInjector.injectTools} 中的动态工具 SYSTEM_PROMPT 注入，
 * 受控制面 {@code enableTools && enableLruTools} 控制，声明 {@code TOOL_DYNAMIC} 槽位。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 内置动态工具提示词插件
 */
public class DynamicToolPromptContributor implements PromptContributor {
    public static final String PLUGIN_NAME = "builtin:prompt:dynamic-tool-loader";
    public static final int PLUGIN_ORDER = 100;

    @Override
    public String name() {
        return PLUGIN_NAME;
    }

    @Override
    public int order() {
        return PLUGIN_ORDER;
    }

    @Override
    public boolean enabled(HitlAgentSession session) {
        HitlAgentContext ctx = session == null ? null : session.getContext();
        return ctx != null && ctx.isEnableTools() && ctx.isEnableLruTools();
    }

    @Override
    public List<PromptSection> contribute(HitlTurnContext ctx) {
        String content = DynamicToolLoaderTools.SYSTEM_PROMPT;
        if (content == null || content.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.singletonList(PromptSection.of(PromptSlot.TOOL_DYNAMIC, 0,
                content, HitlAgentEventType.ECHO_DYNAMIC_TOOL));
    }
}
