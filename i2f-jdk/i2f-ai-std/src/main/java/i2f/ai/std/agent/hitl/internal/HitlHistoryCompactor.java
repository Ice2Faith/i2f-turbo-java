package i2f.ai.std.agent.hitl.internal;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.message.HitlMessageStage;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.hitl.tools.RecycleTools;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 历史压缩与回收协作组件
 * <p>
 * 负责历史截断/总结装配、总结结果重组、ref:// 回收、前置未配对 tool 消息裁剪、置顶 system 合并。
 *
 * @author Ice2Faith
 * @date 2026/12/14
 * @desc 历史压缩与回收
 */
public class HitlHistoryCompactor {
    protected final HitlAgent agent;

    public HitlHistoryCompactor(HitlAgent agent) {
        this.agent = agent;
    }

    /**
     * 判断是否为标准历史消息类型
     */
    public static boolean isStdType(String type) {
        if (type == null) {
            return false;
        }
        for (String item : HitlMessage.Type.stdTypes) {
            if (item.equals(type)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 历史截断 / 总结压缩（兼容入口，委托引擎按插件管线执行）
     *
     * @return true 表示发生了截断或压缩，调用方应继续下一轮推理
     */
    public boolean truncateOrCompressMessageList(HitlAgentSession session) {
        return agent.applyHistoryCompress(session);
    }

    /**
     * 查找第一个指定类型的消息下标
     */
    public static int findFirstIndex(List<HitlMessage> messageList, String type) {
        for (int i = 0; i < messageList.size(); i++) {
            HitlMessage item = messageList.get(i);
            if (item != null && type.equals(item.getType())) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 查找最后一个指定类型的消息下标（不检查下标 0）
     */
    public static int findLastIndex(List<HitlMessage> messageList, String type) {
        for (int i = messageList.size() - 1; i > 0; i--) {
            HitlMessage item = messageList.get(i);
            if (item != null && type.equals(item.getType())) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 上下文总结后的下一轮次消息装配（兼容入口）
     *
     * @return true 表示总结结果已就绪并完成消息重组
     */
    public boolean resolvedSummaryResult(HitlAgentSession session) {
        return resolvedSummaryResult(session, agent.createTurnContext(session));
    }

    /**
     * 上下文总结后的下一轮次消息装配
     * <p>
     * 引擎负责归档被丢弃消息、替换历史列表并触发 SUMMARY_RESOLVED 阶段钩子。
     *
     * @return true 表示总结结果已就绪并完成消息重组
     */
    public boolean resolvedSummaryResult(HitlAgentSession session, HitlTurnContext turn) {
        List<HitlMessage> messageList = session.getMessageList();
        if (messageList == null || messageList.isEmpty()) {
            return false;
        }
        // 上下文总结下的下一轮次消息组装
        if (!hasSummaryMessage(messageList)) {
            return false;
        }

        int lastAssistantMsgIdx = findLastIndex(messageList, HitlMessage.Type.assistant);
        if (lastAssistantMsgIdx >= 0 && hasToolCalls(messageList.get(lastAssistantMsgIdx))) {
            // 最后一条助手消息仍带工具调用，说明总结轮尚未结束
            return false;
        }

        int firstSystemMsgIdx = findFirstIndex(messageList, HitlMessage.Type.system);
        int firstUserMsgIdx = findFirstIndex(messageList, HitlMessage.Type.user);
        int lastUserMsgIdx = findLastIndex(messageList, HitlMessage.Type.user);

        List<HitlMessage> replaceMsgList = new ArrayList<>();
        if (firstSystemMsgIdx >= 0) {
            replaceMsgList.add(messageList.get(firstSystemMsgIdx));
        }
        if (firstUserMsgIdx >= 0) {
            replaceMsgList.add(messageList.get(firstUserMsgIdx));
        }
        if (lastUserMsgIdx >= 0
                && lastUserMsgIdx != firstUserMsgIdx) {
            replaceMsgList.add(messageList.get(lastUserMsgIdx));
        }

        replaceMsgList.add(agent.fromAiMessage(session, new UserMessage("summary all.")));

        if (lastAssistantMsgIdx >= 0) {
            replaceMsgList.add(messageList.get(lastAssistantMsgIdx));
        }

        replaceMsgList.add(agent.fromAiMessage(session, new UserMessage("continue")));

        // 仅归档总结重组丢弃的消息，保证 historyList + messageList 为完整会话历史且尽量不重复
        agent.archiveDiscardedHistory(session, messageList, replaceMsgList, turn);

        // 替换消息列表
        session.setMessageList(new CopyOnWriteArrayList<>(replaceMsgList));
        // 总结重组阶段钩子
        agent.fireMessageStage(session, turn, HitlMessageStage.SUMMARY_RESOLVED, null);
        return true;
    }

    /**
     * 历史中是否存在总结消息
     */
    protected static boolean hasSummaryMessage(List<HitlMessage> messageList) {
        for (HitlMessage item : messageList) {
            if (item != null && HitlMessage.Type.summary.equals(item.getType())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 助手消息是否携带工具调用
     */
    protected static boolean hasToolCalls(HitlMessage message) {
        if (message == null) {
            return false;
        }
        AiMessage aiMessage = message.toAiMessage();
        if (!(aiMessage instanceof AssistantMessage)) {
            return false;
        }
        List<ToolCallRequest> calls = ((AssistantMessage) aiMessage).getToolCallRequestList();
        return calls != null && !calls.isEmpty();
    }

    /**
     * 移除头部未配对的 tool 消息（保持 tool_calls/tool 配对）
     * <p>
     * 从头开始仅移除连续的 tool 标准消息；遇到非标准消息或首个非 tool 标准消息即停止，避免误删。
     *
     * @return 移除的 tool 消息数量
     */
    public static int trimHeadUnpairedToolCalls(List<HitlMessage> effectList) {
        if (effectList == null || effectList.isEmpty()) {
            return 0;
        }
        int trimHeadCount = 0;
        int trimHeadEnd = 0;
        for (int i = 0; i < effectList.size(); i++) {
            HitlMessage item = effectList.get(i);
            if (item == null) {
                break;
            }
            if (!isStdType(item.getType())) {
                // 遇到非标准消息即停止推进，避免误删
                break;
            }
            if (HitlMessage.Type.tool.equals(item.getType())) {
                trimHeadCount++;
                trimHeadEnd = i + 1;
            } else {
                break;
            }
        }
        for (int i = 0; i < trimHeadEnd; i++) {
            effectList.remove(0);
        }
        return trimHeadCount;
    }

    /**
     * 移除头部指定数量的标准消息（包含其间的非标准消息），随后清理头部未配对 tool 消息
     */
    public static void removeEffectHeadMessage(List<HitlMessage> effectList, int removeCount) {
        if (removeCount <= 0 || effectList.isEmpty()) {
            return;
        }
        int removeEnd = 0;
        int count = 0;
        for (int i = 0; i < effectList.size(); i++) {
            HitlMessage item = effectList.get(i);
            removeEnd = i + 1;
            if (item != null && isStdType(item.getType())) {
                count++;
                if (count >= removeCount) {
                    break;
                }
            }
        }
        for (int i = 0; i < removeEnd; i++) {
            effectList.remove(0);
        }
        trimHeadUnpairedToolCalls(effectList);
    }

    /**
     * 将 system 消息合并置顶（包裹 system_scope）
     */
    public static boolean mergeTopSystemMessage(List<AiMessage> messageList, HitlAgentContext ctx) {
        if (!ctx.isEnableMergeTopSystemMessage()) {
            return false;
        }
        List<AiMessage> replaceList = new ArrayList<>();
        List<AiMessage> systemList = new ArrayList<>();

        for (AiMessage item : messageList) {
            if (item instanceof SystemMessage) {
                systemList.add(item);
            } else {
                replaceList.add(item);
            }
        }

        if (systemList.isEmpty()) {
            return false;
        }

        StringBuilder builder = new StringBuilder();
        for (AiMessage item : systemList) {
            builder.append("<system_scope>\n")
                    .append(item.text()).append("\n")
                    .append("</system_scope>\n");
        }
        replaceList.add(0, new SystemMessage(builder.toString()));

        messageList.clear();
        messageList.addAll(replaceList);

        return true;
    }

    /**
     * 回收较久之前的 Tool 消息内容与工具调用参数，减少输入 Token 量
     * <p>
     * 回收映射存储在 Session 数据面，回收后若映射非空或发生变化则发射 echo_recycle_map。
     */
    public void recycleToolMessage(HitlAgentSession session, AiRequest modelReq) {
        HitlAgentContext ctx = session.getContext();
        if (!ctx.isEnableRecycleToolMessage() && !ctx.isEnableRecycleToolArgument()) {
            return;
        }
        Map<String, String> recycleMap = session.getRecycleMap();
        if (recycleMap == null) {
            recycleMap = new ConcurrentHashMap<>();
            session.setRecycleMap(recycleMap);
        }
        // 设置到工具
        RecycleTools.setRecycleMap(recycleMap);

        Map<String, String> beforeRecycleMap = new HashMap<>(recycleMap);

        int toolCount = 0;

        int recycleToolMessageLastKeepCount = ctx.getRecycleToolMessageLastKeepCount() == null ? 20 : ctx.getRecycleToolMessageLastKeepCount();
        if (recycleToolMessageLastKeepCount <= 0) {
            recycleToolMessageLastKeepCount = 20;
        }
        int recycleToolMessageMinLength = ctx.getRecycleToolMessageMinLength() == null ? 512 : ctx.getRecycleToolMessageMinLength();
        if (recycleToolMessageMinLength <= 0) {
            recycleToolMessageMinLength = 512;
        }

        int recycleToolArgumentLastKeepCount = ctx.getRecycleToolArgumentLastKeepCount() == null ? 20 : ctx.getRecycleToolArgumentLastKeepCount();
        if (recycleToolArgumentLastKeepCount <= 0) {
            recycleToolArgumentLastKeepCount = 20;
        }
        int recycleToolArgumentMinLength = ctx.getRecycleToolArgumentMinLength() == null ? 512 : ctx.getRecycleToolArgumentMinLength();
        if (recycleToolArgumentMinLength <= 0) {
            recycleToolArgumentMinLength = 512;
        }

        int size = modelReq.getMessageList().size();

        for (int i = size - 1; i >= 0; i--) {
            AiMessage msg = modelReq.getMessageList().get(i);
            if (msg instanceof ToolMessage) {
                toolCount++;
            }

            if (ctx.isEnableRecycleToolMessage()) {
                if (toolCount > recycleToolMessageLastKeepCount) {
                    if (msg instanceof ToolMessage) {
                        ToolMessage toolMsg = (ToolMessage) msg;
                        String content = toolMsg.getText();
                        if (content != null && content.length() > recycleToolMessageMinLength) {
                            String rep = (String) RecycleTools.recycleArguments(content, recycleToolMessageMinLength, recycleMap);
                            toolMsg.setText(rep);
                            toolMsg.setRawMessage(null);
                        }
                    }
                }
            }

            if (ctx.isEnableRecycleToolArgument()) {
                if (toolCount > recycleToolArgumentLastKeepCount) {
                    if (msg instanceof AssistantMessage) {
                        AssistantMessage assMsg = (AssistantMessage) msg;
                        List<ToolCallRequest> calls = assMsg.getToolCallRequestList();
                        if (calls != null && !calls.isEmpty()) {
                            HitlRuntimeContext runtime = agent.resolveRuntime(session);
                            for (ToolCallRequest func : calls) {
                                String arguments = func.getArguments();
                                if (arguments != null && arguments.length() > recycleToolArgumentMinLength) {
                                    try {
                                        Map<String, Object> argsMap = runtime.jsonSerializer().deserializeAsMap(arguments);
                                        RecycleTools.recycleArguments(argsMap, recycleToolArgumentMinLength, recycleMap);
                                        arguments = runtime.jsonSerializer().serialize(argsMap);
                                        func.setArguments(arguments);
                                    } catch (Exception e) {
                                        // 回收参数失败不影响主流程
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Map<String, String> afterRecycleMap = session.getRecycleMap();
        if (afterRecycleMap != null
                && (!afterRecycleMap.isEmpty() || !afterRecycleMap.equals(beforeRecycleMap))) {
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_RECYCLE_MAP, new HashMap<>(afterRecycleMap));
        }
    }

}
