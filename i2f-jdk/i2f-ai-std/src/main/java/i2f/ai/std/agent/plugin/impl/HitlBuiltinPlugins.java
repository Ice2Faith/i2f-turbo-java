package i2f.ai.std.agent.plugin.impl;

import i2f.ai.std.agent.plugin.HitlPluginRegistry;
import i2f.ai.std.agent.plugin.compress.impl.DefaultHistoryCompressPolicy;
import i2f.ai.std.agent.plugin.prompt.impl.DynamicToolPromptContributor;
import i2f.ai.std.agent.plugin.prompt.impl.PositiveRagPromptContributor;
import i2f.ai.std.agent.plugin.prompt.impl.SkillListPromptContributor;
import i2f.ai.std.agent.plugin.prompt.impl.SkillRecommendPromptContributor;
import i2f.ai.std.agent.plugin.registry.UnmodifiableHitlPluginRegistry;
import i2f.ai.std.agent.plugin.tool.impl.LruToolFilter;

/**
 * 内置默认插件集合
 * <p>
 * 由原 {@code internal/*} 协作组件迁移而来，固定为最低合并优先级，
 * 与容器 / Agent / Session 插件按 {@code name()} 后者覆盖前者。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 内置默认插件注册表
 */
public class HitlBuiltinPlugins {

    protected static final UnmodifiableHitlPluginRegistry REGISTRY = HitlPluginRegistry.of(
            new DynamicToolPromptContributor(),
            new SkillListPromptContributor(),
            new SkillRecommendPromptContributor(),
            new PositiveRagPromptContributor(),
            new LruToolFilter(),
            new DefaultHistoryCompressPolicy()
    );

    /**
     * 获取内置默认插件注册表（不可变单例）
     */
    public static UnmodifiableHitlPluginRegistry registry() {
        return REGISTRY;
    }
}
