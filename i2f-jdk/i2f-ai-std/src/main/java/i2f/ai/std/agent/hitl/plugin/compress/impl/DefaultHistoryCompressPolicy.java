package i2f.ai.std.agent.hitl.plugin.compress.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.internal.HitlHistoryCompactor;
import i2f.ai.std.agent.hitl.plugin.HitlPipeline;
import i2f.ai.std.agent.hitl.plugin.HitlPluginSupport;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.compress.CompressDecision;
import i2f.ai.std.agent.hitl.plugin.compress.HistoryCompressPolicy;
import i2f.ai.std.agent.hitl.plugin.compress.SummaryGenerator;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;

import java.util.ArrayList;
import java.util.List;

/**
 * 内置插件：默认历史截断 / 总结压缩策略
 * <p>
 * 对应原 {@code HitlHistoryCompactor.truncateOrCompressMessageList} 的决策部分：
 * 尾部扫描达到 {@code maxHistoryCount} 后触发，非总结模式保留首 system / 首 user / 末 user；
 * 总结模式清空最后一条有效助手消息的 tool_calls 并产出摘要消息（优先使用插件的 {@link SummaryGenerator}）。
 * 配对修复、归档与替换由引擎统一完成。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 内置默认历史压缩策略插件
 */
public class DefaultHistoryCompressPolicy implements HistoryCompressPolicy {
    public static final String PLUGIN_NAME = "builtin:compress:default";
    public static final int PLUGIN_ORDER = 1000;

    @Override
    public String name() {
        return PLUGIN_NAME;
    }

    @Override
    public int order() {
        return PLUGIN_ORDER;
    }

    @Override
    public boolean enabled(HitlAgentSession session) {
        HitlAgentContext ctx = session == null ? null : session.getContext();
        return ctx != null && ctx.isEnableTruncateHistory();
    }

    @Override
    public CompressDecision decide(HitlTurnContext ctx, List<HitlMessage> history) {
        if (ctx == null) {
            return CompressDecision.notTriggered();
        }
        HitlAgentContext agentContext = ctx.getAgentContext();
        if (agentContext == null || !agentContext.isEnableTruncateHistory()) {
            return CompressDecision.notTriggered();
        }
        if (history == null || history.isEmpty()) {
            return CompressDecision.notTriggered();
        }

        // 获取尾部标准类型的数量
        int lastEffectIdx = -1;
        List<HitlMessage> effectList = new ArrayList<>();
        int effectCount = 0;
        int size = history.size();
        for (int i = size - 1; i > 0; i--) {
            HitlMessage item = history.get(i);
            if (item == null) {
                continue;
            }
            lastEffectIdx = i;

            effectList.add(0, item);
            if (HitlHistoryCompactor.isStdType(item.getType())) {
                effectCount++;
            }
            if (effectCount >= agentContext.getMaxHistoryCount()) {
                break;
            }
        }

        if (effectCount < agentContext.getMaxHistoryCount()) {
            // 未达到上限，不做任何处理
            return CompressDecision.notTriggered();
        }

        // 第一条用户消息 / 系统消息
        int firstUserMsgIdx = HitlHistoryCompactor.findFirstIndex(history, HitlMessage.Type.user);
        int firstSystemMsgIdx = HitlHistoryCompactor.findFirstIndex(history, HitlMessage.Type.system);

        // 最后一条用户消息
        int lastUserMsgIdx = HitlHistoryCompactor.findLastIndex(history, HitlMessage.Type.user);

        // 为了保持 tool_calls/tool 的配对，这里截断得到的 effectList
        // 如果一开头就是 tool 消息，那就是没用的，直接移除掉
        int trimHeadCount = HitlHistoryCompactor.trimHeadUnpairedToolCalls(effectList);

        HitlMessage summaryMessage = null;
        if (agentContext.isEnableSummaryHistory()) {
            // 会话总结模式
            compressBySummary(effectList, trimHeadCount);
            summaryMessage = generateSummaryMessage(ctx);
        } else {
            // 截断模式
            truncateHistory(history, effectList, trimHeadCount,
                    firstSystemMsgIdx, firstUserMsgIdx, lastUserMsgIdx, lastEffectIdx);
        }

        CompressDecision decision = CompressDecision.triggered(effectList);
        decision.setSummaryMessage(summaryMessage);
        return decision;
    }

    /**
     * 会话总结模式压缩：腾出总结位置并清空最后一条有效标准助手消息的工具调用
     */
    protected void compressBySummary(List<HitlMessage> effectList, int trimHeadCount) {
        // 需要额外移除一个位置来使用
        if (trimHeadCount < 1) {
            HitlHistoryCompactor.removeEffectHeadMessage(effectList, 1);
        }

        // 如果最后一条有效标准消息是助手消息，则清空其工具调用，保证配对
        int summSize = effectList.size();
        for (int i = summSize - 1; i > 0; i--) {
            HitlMessage item = effectList.get(i);
            if (item == null) {
                continue;
            }
            if (HitlHistoryCompactor.isStdType(item.getType())) {
                if (HitlMessage.Type.assistant.equals(item.getType())) {
                    AiMessage aiMsg = item.toAiMessage();
                    if (aiMsg instanceof AssistantMessage) {
                        ((AssistantMessage) aiMsg).setToolCallRequestList(null);
                    }
                }
                break;
            }
        }
    }

    /**
     * 截断模式：保留第一条系统消息、第一条用户消息（任务总目标）与最后一条用户消息（最后指令）
     */
    protected void truncateHistory(List<HitlMessage> messageList, List<HitlMessage> effectList,
                                   int trimHeadCount, int firstSystemMsgIdx, int firstUserMsgIdx,
                                   int lastUserMsgIdx, int lastEffectIdx) {
        List<HitlMessage> replaceMsgList = new ArrayList<>();
        if (firstSystemMsgIdx >= 0
                && firstSystemMsgIdx < lastEffectIdx) {
            replaceMsgList.add(messageList.get(firstSystemMsgIdx));
        }
        if (firstUserMsgIdx >= 0
                && firstUserMsgIdx < lastEffectIdx) {
            replaceMsgList.add(messageList.get(firstUserMsgIdx));
        }
        if (lastUserMsgIdx >= 0
                && lastUserMsgIdx != firstUserMsgIdx
                && lastUserMsgIdx < lastEffectIdx) {
            replaceMsgList.add(messageList.get(lastUserMsgIdx));
        }

        // 需要额外移除替换个数位置来使用
        if (trimHeadCount < replaceMsgList.size()) {
            HitlHistoryCompactor.removeEffectHeadMessage(effectList, replaceMsgList.size() - trimHeadCount);
        }

        // 逆序插入头部以保持替换消息原有顺序（含下标 0）
        for (int i = replaceMsgList.size() - 1; i >= 0; i--) {
            effectList.add(0, replaceMsgList.get(i));
        }
    }

    /**
     * 生成总结摘要消息：优先使用管线中启用的自定义 {@link SummaryGenerator}，否则回退内置摘要消息
     */
    protected HitlMessage generateSummaryMessage(HitlTurnContext turn) {
        HitlAgentSession session = turn == null ? null : turn.getSession();
        HitlPipeline pipeline = turn == null ? null : turn.getPipeline();
        SummaryGenerator generator = pipeline == null ? null : pipeline.enabledSummaryGenerator(session);
        if (generator != null) {
            try {
                HitlMessage msg = generator.generate(turn);
                if (msg != null) {
                    return msg;
                }
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("generate", generator, e);
            }
        }
        return HitlMessage.fromSummary(true);
    }
}
