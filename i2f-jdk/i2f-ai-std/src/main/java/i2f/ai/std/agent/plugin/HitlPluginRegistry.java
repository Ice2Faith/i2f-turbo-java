package i2f.ai.std.agent.plugin;

import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.agent.plugin.registry.ContextHitlPluginRegistry;
import i2f.ai.std.agent.plugin.registry.UnmodifiableHitlPluginRegistry;
import i2f.context.std.IContext;

import java.util.*;

/**
 * HitlAgent 插件注册表接口
 * <p>
 * 统一抽象插件来源：不可变快照实现 {@link UnmodifiableHitlPluginRegistry}、
 * 容器动态实现 {@link ContextHitlPluginRegistry}。
 * {@link #plugins()} 契约：返回当前插件快照列表（已过滤 null 并按 order 升序稳定排序），
 * 调用方修改返回列表不影响注册表自身；动态实现允许每次调用返回不同内容。
 *
 * @author Ice2Faith
 * @date 2026/12/28 17:13
 * @desc 插件注册表接口
 */
public interface HitlPluginRegistry {
    /**
     * 获取当前插件快照列表（按 order 升序稳定排序，不含 null 插件）
     */
    List<HitlAgentPlugin> plugins();

    /**
     * 按能力接口筛选插件（保持注册表顺序）
     */
    default <T extends HitlAgentPlugin> List<T> pluginsOf(Class<T> type) {
        if (type == null) {
            return new ArrayList<>();
        }
        List<HitlAgentPlugin> plugins = plugins();
        if (plugins == null || plugins.isEmpty()) {
            return new ArrayList<>();
        }
        List<T> ret = new ArrayList<>();
        for (HitlAgentPlugin plugin : plugins) {
            if (type.isInstance(plugin)) {
                ret.add(type.cast(plugin));
            }
        }
        return ret;
    }

    /**
     * 是否为空注册表
     */
    default boolean isEmpty() {
        List<HitlAgentPlugin> plugins = plugins();
        return plugins == null || plugins.isEmpty();
    }

    /**
     * 查找指定名称的插件
     */
    default HitlAgentPlugin pluginOfName(String name) {
        if (name == null) {
            return null;
        }
        List<HitlAgentPlugin> plugins = plugins();
        if (plugins == null || plugins.isEmpty()) {
            return null;
        }
        for (HitlAgentPlugin plugin : plugins) {
            if (name.equals(plugin.name())) {
                return plugin;
            }
        }
        return null;
    }

    /**
     * 当前注册表是否包含指定插件实例
     */
    default boolean contains(HitlAgentPlugin plugin) {
        if (plugin == null) {
            return false;
        }
        List<HitlAgentPlugin> plugins = plugins();
        if (plugins == null || plugins.isEmpty()) {
            return false;
        }
        return plugins.contains(plugin);
    }

    /**
     * 插件非空且是否启用（异常由调用方统一处理）
     */
    default boolean enabled(HitlAgentPlugin plugin, HitlAgentSession session) {
        return plugin != null && plugin.enabled(session);
    }

    static UnmodifiableHitlPluginRegistry empty() {
        return HitlPluginRegistry.empty();
    }

    /**
     * 由插件集合构造不可变注册表
     */
    static UnmodifiableHitlPluginRegistry of(Collection<? extends HitlAgentPlugin> plugins) {
        if (plugins == null || plugins.isEmpty()) {
            return HitlPluginRegistry.empty();
        }
        return UnmodifiableHitlPluginRegistry.of(plugins);
    }

    /**
     * 由插件数组构造不可变注册表
     */
    static UnmodifiableHitlPluginRegistry of(HitlAgentPlugin... plugins) {
        if (plugins == null || plugins.length == 0) {
            return HitlPluginRegistry.empty();
        }
        return of(Arrays.asList(plugins));
    }

    /**
     * 由容器上下文构造动态注册表（每次查询容器获取最新插件集合）
     */
    static ContextHitlPluginRegistry of(IContext context) {
        return new ContextHitlPluginRegistry(context);
    }

    /**
     * 按优先级从低到高合并多个注册表，同名插件后者覆盖前者，返回不可变注册表快照
     */
    static UnmodifiableHitlPluginRegistry merge(HitlPluginRegistry... registries) {
        if (registries == null || registries.length == 0) {
            return HitlPluginRegistry.empty();
        }
        Map<String, HitlAgentPlugin> merged = new LinkedHashMap<>();
        for (HitlPluginRegistry registry : registries) {
            if (registry == null) {
                continue;
            }
            List<HitlAgentPlugin> plugins = registry.plugins();
            if (plugins == null || plugins.isEmpty()) {
                continue;
            }
            for (HitlAgentPlugin plugin : plugins) {
                if (plugin == null) {
                    continue;
                }
                String key = plugin.name();
                if (key == null) {
                    key = plugin.getClass().getName();
                }
                // 后者覆盖前者，并移动到后方保持覆盖后的注册顺序
                merged.remove(key);
                merged.put(key, plugin);
            }
        }
        return UnmodifiableHitlPluginRegistry.of(merged.values());
    }

}
