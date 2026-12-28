package i2f.ai.std.agent.hitl.plugin;

import java.util.ArrayList;
import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/12/28 17:13
 * @desc
 */
public interface IHitlPluginRegistry {
    /**
     * 获取全部不可变插件列表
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

}
