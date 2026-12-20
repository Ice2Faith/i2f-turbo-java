package i2f.ai.std.agent.hitl.plugin.prompt.impl;

import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlPromptInjector;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSection;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSlot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 旧 API 适配器：会话级 {@link HitlPromptInjector} 转为 {@link PromptContributor}
 * <p>
 * 声明 {@code DYNAMIC_TURN} 槽位且 order 最大，保持原有“最靠近对话消息”的注入位置；
 * 每次触发时动态读取 {@code session.getPromptInjector()}。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 系统提示词注入器适配插件
 */
public class PromptInjectorPluginAdapter implements PromptContributor {
    public static final String PLUGIN_NAME = "adapter:prompt-injector";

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
        return session != null && session.getPromptInjector() != null;
    }

    @Override
    public List<PromptSection> contribute(HitlTurnContext ctx) {
        HitlAgentSession session = ctx == null ? null : ctx.getSession();
        HitlPromptInjector injector = session == null ? null : session.getPromptInjector();
        if (injector == null) {
            return Collections.emptyList();
        }
        List<String> prompts = injector.inject(session);
        if (prompts == null || prompts.isEmpty()) {
            return Collections.emptyList();
        }
        List<PromptSection> sections = new ArrayList<>();
        int index = 0;
        for (String content : prompts) {
            if (content == null || content.trim().isEmpty()) {
                continue;
            }
            sections.add(PromptSection.of(PromptSlot.DYNAMIC_TURN, index++, content,
                    HitlAgentEventType.ECHO_SYSTEM_INJECT));
        }
        return sections;
    }
}
