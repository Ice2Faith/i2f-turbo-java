package i2f.ai.std.agent.hitl.plugin.registry;

import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.IHitlPluginRegistry;
import i2f.context.std.IContext;

import java.util.Comparator;
import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/12/28 17:09
 * @desc
 */
public class ContextHitlPluginRegistry implements IHitlPluginRegistry {
    protected IContext context;

    /**
     * 获取全部不可变插件列表
     */
    @Override
    public List<HitlAgentPlugin> plugins() {
        List<HitlAgentPlugin> beans = context.getBeans(HitlAgentPlugin.class);
        beans.sort(Comparator.comparing(HitlAgentPlugin::order));
        return beans;
    }

}
