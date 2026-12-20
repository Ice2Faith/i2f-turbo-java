package i2f.ai.std.agent.hitl.plugin.compress;

import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;

import java.util.List;

/**
 * 历史压缩策略插件（决策类）
 * <p>
 * 返回是否需要压缩以及压缩后的保留消息列表；引擎按 order 依次询问，
 * 采用第一个 triggered 的决策并统一应用与归档。内置默认策略 order 靠后，仅当没有自定义策略命中时生效。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 历史压缩策略插件
 */
public interface HistoryCompressPolicy extends HitlAgentPlugin {

    /**
     * 生成本轮历史压缩决策
     *
     * @param ctx     本轮推理上下文
     * @param history 当前历史消息快照（只读，请勿直接修改 session.messageList）
     * @return 压缩决策；返回 null 或 triggered=false 表示策略不命中
     */
    CompressDecision decide(HitlTurnContext ctx, List<HitlMessage> history);
}
