package i2f.ai.std.agent.hitl.internal;

import i2f.ai.std.agent.hitl.*;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.plugin.HitlTurnContext;
import i2f.ai.std.agent.hitl.plugin.message.HitlMessageStage;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 会话运行期支撑组件
 * <p>
 * 负责会话容器懒初始化、回收映射归一化与待处理消息安全边界投递。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 会话运行期初始化与插话投递支撑
 */
public class HitlSessionSupport {

    protected HitlSessionSupport() {
    }

    /**
     * 懒初始化会话运行时容器，保证驱动期间容器类型与空值安全
     */
    public static void ensureRuntime(HitlAgent agent, HitlAgentSession session) {
        if (session == null) {
            throw new IllegalArgumentException("session must not be null!");
        }
        if (session.getContext() == null) {
            session.setContext(new HitlAgentContext());
        }
        if (!(session.getMessageList() instanceof CopyOnWriteArrayList)) {
            List<HitlMessage> messages = new ArrayList<>();
            if (session.getMessageList() != null) {
                for (HitlMessage item : session.getMessageList()) {
                    if (item != null) {
                        messages.add(item);
                    }
                }
            }
            session.setMessageList(new CopyOnWriteArrayList<>(messages));
        }
        if (session.getContext().isEnableKeepHistoryList()) {
            if (!(session.getHistoryList() instanceof CopyOnWriteArrayList)) {
                List<HitlMessage> history = session.getHistoryList();
                session.setHistoryList(new CopyOnWriteArrayList<>(history == null ? new ArrayList<>() : history));
            }
        } else if (session.getHistoryList() != null) {
            // 关闭保留历史归档时释放已有归档，后续截断/总结不再写入
            session.setHistoryList(null);
        }
        if (!(session.getToolList() instanceof CopyOnWriteArrayList)) {
            List<ToolDefinition> tools = session.getToolList();
            session.setToolList(new CopyOnWriteArrayList<>(tools == null ? new ArrayList<>() : tools));
        }
        if (!(session.getPendingMessageList() instanceof CopyOnWriteArrayList)) {
            List<HitlMessage> pending = session.getPendingMessageList();
            session.setPendingMessageList(new CopyOnWriteArrayList<>(pending == null ? new ArrayList<>() : pending));
        }
        if (session.getLruToolNames() == null) {
            session.setLruToolNames(new ArrayList<>());
        }
        if (session.getToolCallCountMap() == null) {
            session.setToolCallCountMap(new ConcurrentHashMap<>());
        }
        if (session.getToolFailureCountMap() == null) {
            session.setToolFailureCountMap(new ConcurrentHashMap<>());
        }
        normalizeRecycleMap(session);
        // 触发会话互斥锁懒创建，确保后续加锁使用稳定实例
        session.compute(s -> {
        });
        session.eventConsumers();
        session.pendingMessageActionMap();
        // 重建插件管线快照（双检）：会话创建 / 插件注册表或运行时上下文变化时生效
        if (session.isPluginPipelineDirty() || session.getPluginPipeline() == null) {
            synchronized (session.mutex()) {
                if (session.isPluginPipelineDirty() || session.getPluginPipeline() == null) {
                    session.setPluginPipeline(agent.buildPipeline(session));
                    session.setPluginPipelineDirty(false);
                }
            }
        }
    }

    /**
     * 归一化回收映射：保证为 ConcurrentHashMap 且不含 null key/value
     */
    public static void normalizeRecycleMap(HitlAgentSession session) {
        Map<String, String> map = session.getRecycleMap();
        if (map == null) {
            session.setRecycleMap(new ConcurrentHashMap<>());
            return;
        }
        if (map instanceof ConcurrentHashMap) {
            return;
        }
        Map<String, String> normalized = new ConcurrentHashMap<>();
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            normalized.put(entry.getKey(), entry.getValue());
        }
        session.setRecycleMap(normalized);
    }

    /**
     * 判断历史是否处于插话安全边界：
     * 最后一条标准消息不能是带 tool_calls 的 assistant（保证 assistant(tool_calls) 后紧跟同序 tool 消息）
     */
    public static boolean isInterjectSafeBoundary(List<HitlMessage> messageList) {
        HitlMessage lastStd = HitlContextInjector.findLastStdMessage(messageList);
        if (lastStd == null) {
            return true;
        }
        if (!HitlMessage.Type.assistant.equals(lastStd.getType())) {
            return true;
        }
        AiMessage aiMsg = lastStd.toAiMessage();
        if (aiMsg instanceof AssistantMessage) {
            List<ToolCallRequest> calls = ((AssistantMessage) aiMsg).getToolCallRequestList();
            return calls == null || calls.isEmpty();
        }
        return true;
    }

    /**
     * 判断当前是否处于总结独占轮：总结轮期间不投递插话
     */
    public static boolean isSummaryExclusive(HitlAgentSession session) {
        if (HitlRequest.Action.summary.equals(session.getActiveAction())) {
            return true;
        }
        List<HitlMessage> messageList = session.getMessageList();
        if (messageList == null) {
            return false;
        }
        for (HitlMessage item : messageList) {
            if (item != null && HitlMessage.Type.summary.equals(item.getType())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 在安全边界按 FIFO 一次性投递全部待处理消息
     * <p>
     * 每条消息先发射 echo_interject 回显，再触发 INTERJECT_DELIVERED 阶段钩子，
     * 然后写入 session.messageList 与当前模型请求消息列表；
     * 若该消息关联了 action，则写入 session.activeAction。
     */
    public static void drainPendingMessages(HitlAgent agent, HitlAgentSession session,
                                            AiRequest modelReq, HitlTurnContext turn) {
        if (session == null) {
            return;
        }
        List<HitlMessage> pending = session.getPendingMessageList();
        if (pending == null || pending.isEmpty()) {
            return;
        }
        if (isSummaryExclusive(session)) {
            return;
        }
        if (!isInterjectSafeBoundary(session.getMessageList())) {
            return;
        }
        if (turn == null) {
            turn = agent.createTurnContext(session);
        }

        List<HitlMessage> deliverList = session.computeResult(s -> {
            List<HitlMessage> list = s.getPendingMessageList();
            if (list == null || list.isEmpty()) {
                return null;
            }
            List<HitlMessage> ret = new ArrayList<>(list);
            list.clear();
            return ret;
        });
        if (deliverList == null || deliverList.isEmpty()) {
            return;
        }

        Map<HitlMessage, String> actionMap = session.pendingMessageActionMap();
        for (HitlMessage msg : deliverList) {
            if (msg == null) {
                continue;
            }
            // 先回显，再触发投递阶段钩子，最后写入历史
            HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_INTERJECT, msg);
            agent.fireMessageStage(session, turn, HitlMessageStage.INTERJECT_DELIVERED, msg);
            session.getMessageList().add(msg);
            if (modelReq != null && modelReq.getMessageList() != null) {
                AiMessage aiMsg = agent.toAiMessage(session, msg);
                if (aiMsg != null) {
                    modelReq.getMessageList().add(aiMsg);
                }
            }
            String action = session.computeResult(s -> actionMap.remove(msg));
            if (action != null && !action.isEmpty()) {
                session.setActiveAction(action);
            }
        }
    }
}
