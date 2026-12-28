package i2f.ai.std.agent.plugin.registry;

import i2f.ai.std.agent.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.plugin.IHitlPluginRegistry;
import i2f.context.impl.ListableNamingContext;
import i2f.context.std.IContext;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 基于 {@link IContext} 的动态插件注册表
 * <p>
 * 每次 {@link #plugins()} 都从容器按类型获取全部 {@link HitlAgentPlugin} Bean，
 * 过滤 null 后按 {@link HitlAgentPlugin#order()} 稳定排序返回副本，容器动态变化在下一次调用生效。
 *
 * @author Ice2Faith
 * @date 2026/12/28 17:09
 * @desc 基于容器上下文的动态插件注册表
 */
@Data
@NoArgsConstructor
public class ContextHitlPluginRegistry implements IHitlPluginRegistry {
    /**
     * 依赖容器，默认空容器（未注册任何 Bean）
     */
    protected IContext context = new ListableNamingContext();

    /**
     * @param context 依赖容器，可为 null（为 null 时视为空插件集合）
     */
    public ContextHitlPluginRegistry(IContext context) {
        this.context = context;
    }

    /**
     * 获取当前容器中的插件快照列表（过滤 null，按 order 升序稳定排序返回副本）
     */
    @Override
    public List<HitlAgentPlugin> plugins() {
        List<HitlAgentPlugin> ret = new ArrayList<>();
        if (context == null) {
            return ret;
        }
        List<HitlAgentPlugin> beans = context.getBeans(HitlAgentPlugin.class);
        if (beans == null || beans.isEmpty()) {
            return ret;
        }
        for (HitlAgentPlugin item : beans) {
            if (item != null) {
                ret.add(item);
            }
        }
        // List.sort 为稳定排序，order 相同保持容器返回顺序
        ret.sort(Comparator.comparing(HitlAgentPlugin::order));
        return ret;
    }

}
