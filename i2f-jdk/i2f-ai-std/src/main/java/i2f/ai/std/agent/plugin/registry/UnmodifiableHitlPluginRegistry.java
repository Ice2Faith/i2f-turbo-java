package i2f.ai.std.agent.plugin.registry;

import i2f.ai.std.agent.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.plugin.HitlPluginRegistry;

import java.util.*;

/**
 * HitlAgent 插件注册表（不可变快照）
 * <p>
 * 保存合并后的插件集合：同名插件按合并优先级后者覆盖前者；
 * 排序规则为 {@code (order, 注册顺序)}，通过稳定排序保证顺序确定性。
 * 便捷工厂与合并方法见 {@link HitlPluginRegistry#of(java.util.Collection)}、
 * {@link HitlPluginRegistry#merge(HitlPluginRegistry...)} 等静态方法。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 插件注册表
 */
public class UnmodifiableHitlPluginRegistry implements HitlPluginRegistry {

    /**
     * 空注册表
     */
    public static final UnmodifiableHitlPluginRegistry EMPTY = new UnmodifiableHitlPluginRegistry(Collections.<HitlAgentPlugin>emptyList());

    /**
     * 合并并按插件 order 稳定排序后的不可变插件列表
     */
    protected final List<HitlAgentPlugin> plugins;

    protected UnmodifiableHitlPluginRegistry(Collection<? extends HitlAgentPlugin> plugins) {
        List<HitlAgentPlugin> list = new ArrayList<>();
        if (plugins != null) {
            for (HitlAgentPlugin item : plugins) {
                if (item != null) {
                    list.add(item);
                }
            }
        }
        // List.sort 为稳定排序，order 相同保持注册顺序
        list.sort(Comparator.comparing(HitlAgentPlugin::order));
        this.plugins = Collections.unmodifiableList(list);
    }

    public static UnmodifiableHitlPluginRegistry of(Collection<? extends HitlAgentPlugin> plugins) {
        if (plugins == null || plugins.isEmpty()) {
            return EMPTY;
        }
        return new UnmodifiableHitlPluginRegistry(plugins);
    }

    public static UnmodifiableHitlPluginRegistry of(HitlPluginRegistry registry) {
        if (registry == null) {
            return EMPTY;
        }
        return of(registry.plugins());
    }

    /**
     * 获取全部插件列表副本（修改副本不影响注册表）
     */
    @Override
    public List<HitlAgentPlugin> plugins() {
        return new ArrayList<>(plugins);
    }

    /**
     * 是否为空注册表
     */
    @Override
    public boolean isEmpty() {
        return plugins.isEmpty();
    }

}
