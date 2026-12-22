package i2f.ai.std.agent.hitl.plugin.prompt.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.internal.HitlContextInjector;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSection;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSlot;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.rag.RagEmbeddingRecommendUtils;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.skill.SkillDefinition;
import i2f.ai.std.skill.SkillsTools;

import java.util.Collections;
import java.util.List;

/**
 * 内置插件：技能语义推荐提示词注入
 * <p>
 * 对应原 {@code HitlContextInjector.recommendSkills}，根据最后一条用户消息做技能语义推荐，
 * 受控制面 {@code enableSkills && enableTools && enableSkillRecommend} 控制，声明 {@code SKILL_RECOMMEND} 槽位。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 内置技能推荐提示词插件
 */
public class SkillRecommendPromptContributor implements PromptContributor {
    public static final String PLUGIN_NAME = "builtin:prompt:skill-recommend";
    public static final int PLUGIN_ORDER = 300;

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
        return ctx != null && ctx.isEnableSkills() && ctx.isEnableTools() && ctx.isEnableSkillRecommend();
    }

    @Override
    public List<PromptSection> contribute(HitlTurnContext ctx) {
        HitlAgentContext agentContext = ctx == null ? null : ctx.getAgentContext();
        HitlRuntimeContext runtime = ctx == null ? null : ctx.getRuntime();
        HitlAgentSession session = ctx == null ? null : ctx.getSession();
        if (agentContext == null || runtime == null || session == null) {
            return Collections.emptyList();
        }
        if (!agentContext.isEnableSkills() || !agentContext.isEnableTools()) {
            return Collections.emptyList();
        }
        if (!agentContext.isEnableSkillRecommend()) {
            return Collections.emptyList();
        }
        SkillsTools skillsTools = runtime.skillsTools();
        RagWorker ragWorker = runtime.ragWorker();
        if (skillsTools == null || ragWorker == null || ragWorker.getModel() == null) {
            return Collections.emptyList();
        }
        List<SkillDefinition> skills = skillsTools.getSkillDefinitions();
        if (skills == null || skills.isEmpty()) {
            return Collections.emptyList();
        }

        String userText = HitlContextInjector.findLastUserText(session.getMessageList());
        if (userText == null) {
            return Collections.emptyList();
        }

        List<SkillDefinition> recommendList = RagEmbeddingRecommendUtils.recommendSkills(
                userText, skills,
                agentContext.getSkillRecommendCount(),
                ragWorker.getModel(),
                runtime.embeddingCache()
        );

        // 没有推荐，直接返回
        if (recommendList.isEmpty()) {
            return Collections.emptyList();
        }

        StringBuilder builder = new StringBuilder();
        builder.append("# 技能推荐\n");
        builder.append("\n");

        for (SkillDefinition def : recommendList) {
            builder.append("- 技能名称：").append(def.getName()).append("\n");
            builder.append("\t- 技能描述：").append(def.getDescription()).append("\n");
        }

        return Collections.singletonList(PromptSection.of(PromptSlot.SKILL_RECOMMEND, 0,
                builder.toString(), HitlAgentEventType.ECHO_SYSTEM_INJECT));
    }
}
