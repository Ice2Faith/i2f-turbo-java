package i2f.ai.std.agent.hitl.plugin.prompt.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSection;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSlot;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.skill.SkillDefinition;
import i2f.ai.std.skill.SkillsHelper;
import i2f.ai.std.skill.SkillsTools;

import java.util.Collections;
import java.util.List;

/**
 * 内置插件：技能清单提示词注入
 * <p>
 * 对应原 {@code HitlContextInjector.injectSkills} 中的技能清单注入，
 * 受控制面 {@code enableSkills && enableTools} 控制，声明 {@code SKILL_LIST} 槽位。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 内置技能清单提示词插件
 */
public class SkillListPromptContributor implements PromptContributor {
    public static final String PLUGIN_NAME = "builtin:prompt:skill-list";
    public static final int PLUGIN_ORDER = 200;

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
        return ctx != null && ctx.isEnableSkills() && ctx.isEnableTools();
    }

    @Override
    public List<PromptSection> contribute(HitlTurnContext ctx) {
        HitlAgentContext agentContext = ctx == null ? null : ctx.getAgentContext();
        HitlRuntimeContext runtime = ctx == null ? null : ctx.getRuntime();
        if (agentContext == null || runtime == null) {
            return Collections.emptyList();
        }
        if (!agentContext.isEnableSkills() || !agentContext.isEnableTools()) {
            return Collections.emptyList();
        }
        SkillsTools skillsTools = runtime.skillsTools();
        if (skillsTools == null) {
            return Collections.emptyList();
        }
        List<SkillDefinition> definitions = skillsTools.getSkillDefinitions();
        String content = SkillsHelper.convertSkillDefinitionsAsSystemPrompt(definitions);
        if (content == null || content.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.singletonList(PromptSection.of(PromptSlot.SKILL_LIST, 0,
                content, HitlAgentEventType.ECHO_SKILL));
    }
}
