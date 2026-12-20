package i2f.ai.std.agent.hitl.plugin;

import i2f.ai.std.agent.hitl.HitlAgentSession;

import java.util.*;

/**
 * HitlAgent 插件注册表（不可变）
 * <p>
 * 保存合并后的插件集合：同名插件按合并优先级后者覆盖前者；
 * 排序规则为 {@code (order, 注册顺序)}，通过稳定排序保证顺序确定性。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 插件注册表
 */
public class HitlPluginRegistry {

    /**
     * 空注册表
     */
    public static final HitlPluginRegistry EMPTY = new HitlPluginRegistry(Collections.<HitlAgentPlugin>emptyList());

    /**
     * 合并并按插件 order 稳定排序后的不可变插件列表
     */
    protected final List<HitlAgentPlugin> plugins;

    protected HitlPluginRegistry(Collection<? extends HitlAgentPlugin> plugins) {
        List<HitlAgentPlugin> list = new ArrayList<>();
        if (plugins != null) {
            for (HitlAgentPlugin item : plugins) {
                if (item != null) {
                    list.add(item);
                }
            }
        }
        // List.sort 为稳定排序，order 相同保持注册顺序
        Collections.sort(list, new Comparator<HitlAgentPlugin>() {
            @Override
            public int compare(HitlAgentPlugin o1, HitlAgentPlugin o2) {
                return Integer.compare(o1.order(), o2.order());
            }
        });
        this.plugins = Collections.unmodifiableList(list);
    }

    /**
     * 由插件集合构造注册表
     */
    public static HitlPluginRegistry of(Collection<? extends HitlAgentPlugin> plugins) {
        if (plugins == null || plugins.isEmpty()) {
            return EMPTY;
        }
        return new HitlPluginRegistry(plugins);
    }

    /**
     * 由插件数组构造注册表
     */
    public static HitlPluginRegistry of(HitlAgentPlugin... plugins) {
        if (plugins == null || plugins.length == 0) {
            return EMPTY;
        }
        return of(Arrays.asList(plugins));
    }

    /**
     * 按优先级从低到高合并多个注册表，同名插件后者覆盖前者
     */
    public static HitlPluginRegistry merge(HitlPluginRegistry... registries) {
        if (registries == null || registries.length == 0) {
            return EMPTY;
        }
        Map<String, HitlAgentPlugin> merged = new LinkedHashMap<>();
        for (HitlPluginRegistry registry : registries) {
            if (registry == null) {
                continue;
            }
            for (HitlAgentPlugin plugin : registry.plugins) {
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
        if (merged.isEmpty()) {
            return EMPTY;
        }
        return new HitlPluginRegistry(merged.values());
    }

    /**
     * 获取全部不可变插件列表
     */
    public List<HitlAgentPlugin> plugins() {
        return plugins;
    }

    /**
     * 按能力接口筛选插件（保持注册表顺序）
     */
    public <T extends HitlAgentPlugin> List<T> pluginsOf(Class<T> type) {
        if (type == null || plugins.isEmpty()) {
            return Collections.emptyList();
        }
        List<T> ret = new ArrayList<>();
        for (HitlAgentPlugin plugin : plugins) {
            if (type.isInstance(plugin)) {
                ret.add(type.cast(plugin));
            }
        }
        return Collections.unmodifiableList(ret);
    }

    /**
     * 是否为空注册表
     */
    public boolean isEmpty() {
        return plugins.isEmpty();
    }

    /**
     * 查找指定名称的插件
     */
    public HitlAgentPlugin pluginOfName(String name) {
        if (name == null) {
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
    public boolean contains(HitlAgentPlugin plugin) {
        return plugin != null && plugins.contains(plugin);
    }

    /**
     * 插件非空且是否启用（异常由调用方统一处理）
     */
    public boolean enabled(HitlAgentPlugin plugin, HitlAgentSession session) {
        return plugin != null && plugin.enabled(session);
    }
}
