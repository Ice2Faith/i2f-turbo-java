package i2f.ai.std.agent.hitl.plugin.prompt.impl;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.internal.HitlContextInjector;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSection;
import i2f.ai.std.agent.hitl.plugin.prompt.PromptSlot;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.rag.RagTools;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.rag.data.RagSearchResultItem;

import java.util.Collections;
import java.util.List;

/**
 * 内置插件：主动 RAG 检索提示词注入
 * <p>
 * 对应原 {@code HitlContextInjector.injectPositiveRag}，最后一条标准消息为 user 时执行主动检索，
 * 受控制面 {@code enableRags && enablePositiveRag} 控制，声明 {@code RAG_POSITIVE} 槽位。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 内置主动 RAG 提示词插件
 */
public class PositiveRagPromptContributor implements PromptContributor {
    public static final String PLUGIN_NAME = "builtin:prompt:positive-rag";
    public static final int PLUGIN_ORDER = 400;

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
        return ctx != null && ctx.isEnableRags() && ctx.isEnablePositiveRag();
    }

    @Override
    public List<PromptSection> contribute(HitlTurnContext ctx) {
        HitlAgentContext agentContext = ctx == null ? null : ctx.getAgentContext();
        HitlRuntimeContext runtime = ctx == null ? null : ctx.getRuntime();
        HitlAgentSession session = ctx == null ? null : ctx.getSession();
        if (agentContext == null || runtime == null || session == null) {
            return Collections.emptyList();
        }
        if (!agentContext.isEnableRags() || !agentContext.isEnablePositiveRag()) {
            return Collections.emptyList();
        }
        RagWorker ragWorker = runtime.ragWorker();
        if (ragWorker == null || ragWorker.getModel() == null) {
            return Collections.emptyList();
        }
        // 仅最后一条标准消息为 user 时才进行主动 RAG 检索
        HitlMessage lastMsg = HitlContextInjector.findLastStdMessage(session.getMessageList());
        if (lastMsg == null || !HitlMessage.Type.user.equals(lastMsg.getType())) {
            return Collections.emptyList();
        }
        AiMessage aiMsg = lastMsg.toAiMessage();
        if (aiMsg == null || aiMsg.text() == null || aiMsg.text().isEmpty()) {
            return Collections.emptyList();
        }
        RagTools rag = new RagTools(ragWorker);
        RagTools.RagSearchResult result = rag.rag_search(aiMsg.text(), agentContext.getPositiveRagCount());
        List<RagSearchResultItem> results = result == null ? null : result.getResults();
        if (results == null || results.isEmpty()) {
            return Collections.emptyList();
        }
        String content = "search relative documents: \n\n" + runtime.jsonSerializer().serialize(result);
        return Collections.singletonList(PromptSection.of(PromptSlot.RAG_POSITIVE, 0,
                content, HitlAgentEventType.ECHO_SYSTEM_INJECT));
    }
}
