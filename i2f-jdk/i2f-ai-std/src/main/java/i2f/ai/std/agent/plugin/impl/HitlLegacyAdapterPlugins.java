package i2f.ai.std.agent.plugin.impl;

import i2f.ai.std.agent.plugin.HitlPluginRegistry;
import i2f.ai.std.agent.plugin.approval.impl.ApprovalStrategyPluginAdapter;
import i2f.ai.std.agent.plugin.prompt.impl.PromptInjectorPluginAdapter;
import i2f.ai.std.agent.plugin.registry.UnmodifiableHitlPluginRegistry;
import i2f.ai.std.agent.plugin.tool.impl.ToolCallInterceptorPluginAdapter;

/**
 * 旧 API 兼容适配器集合
 * <p>
 * 将 {@code HitlPromptInjector / HitlToolCallInterceptor / HitlToolCallApprovalStrategy}
 * 适配为内置插件，合并优先级高于内置默认插件、低于容器 / Agent / Session 插件。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 旧 API 适配器注册表
 */
public class HitlLegacyAdapterPlugins {

    protected static final UnmodifiableHitlPluginRegistry REGISTRY = HitlPluginRegistry.of(
            new ApprovalStrategyPluginAdapter(),
            new PromptInjectorPluginAdapter(),
            new ToolCallInterceptorPluginAdapter()
    );

    /**
     * 获取旧 API 适配器注册表（不可变单例）
     */
    public static UnmodifiableHitlPluginRegistry registry() {
        return REGISTRY;
    }
}
