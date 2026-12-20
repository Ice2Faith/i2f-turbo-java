package i2f.ai.std.agent.hitl.plugin;

import i2f.ai.std.agent.hitl.HitlAgentSession;

/**
 * HitlAgent 插件标识接口
 * <p>
 * 一个插件类可同时实现多个能力接口（mixin），每个能力接口对应一个扩展点。
 * 插件应保持无状态，环境依赖从回调参数 {@link HitlTurnContext} 获取，
 * 会话级数据写入 {@code session.extensions} / {@code session.cache}。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 插件标识接口
 */
public interface HitlAgentPlugin {

    /**
     * 插件唯一名称，相同名称按合并优先级后者覆盖前者
     */
    default String name() {
        return getClass().getName();
    }

    /**
     * 同阶段内排序，越小越先执行
     */
    default int order() {
        return 0;
    }

    /**
     * 每轮/每次触发前判定插件是否启用
     *
     * @param session 当前会话数据面
     * @return true 表示启用，false 表示本轮跳过
     */
    default boolean enabled(HitlAgentSession session) {
        return true;
    }

    /**
     * 变换/决策类插件发生异常时是否降级为忽略（默认 fail-fast）
     */
    default boolean failOpen() {
        return false;
    }
}
