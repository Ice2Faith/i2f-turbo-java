package i2f.ai.std.agent.hitl.test.gui;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.event.HitlAgentEvent;
import i2f.ai.std.agent.hitl.test.HitlTestLog;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.form.dialog.common.ModernUi;

import java.awt.Color;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * GUI 展示层渲染工具：事件、消息、状态与诊断信息格式化
 *
 * @author Ice2Faith
 * @date 2026/12/15
 * @desc GUI 渲染辅助工具
 */
public final class GuiRenderUtil {

    /**
     * 事件流面板单条事件载荷最大展示长度，完整载荷仍写入标准日志文件
     */
    public static final int EVENT_PAYLOAD_MAX_LENGTH = 400;

    public static final Color COLOR_ASSISTANT = new Color(0x1E, 0x8E, 0x3E);
    public static final Color COLOR_TOOL = new Color(0xB2, 0x6A, 0x00);
    public static final Color COLOR_SUMMARY = new Color(0x7B, 0x3F, 0xA6);
    public static final Color COLOR_ERROR = new Color(0xC6, 0x28, 0x28);
    public static final Color COLOR_WARN = new Color(0xB2, 0x6A, 0x00);

    private GuiRenderUtil() {
    }

    /**
     * 格式化单条事件为事件流面板的一行文本（敏感字段脱敏，过长载荷截断）
     */
    public static String formatEventLine(HitlAgentEvent event) {
        if (event == null) {
            return "";
        }
        String time = new SimpleDateFormat("HH:mm:ss.SSS").format(new Date(event.getTimestamp()));
        String head = "[#" + event.getSeq() + "][" + time + "] " + event.getType();
        Object data = event.getData();
        if (data == null) {
            return head;
        }
        return head + " => " + abbreviate(formatEventData(data), EVENT_PAYLOAD_MAX_LENGTH);
    }

    /**
     * 格式化事件载荷为单行文本
     */
    public static String formatEventData(Object data) {
        if (data == null) {
            return "";
        }
        String text;
        if (data instanceof HitlMessage) {
            text = summarizeMessage((HitlMessage) data);
        } else if (data instanceof ToolCallRequest) {
            text = summarizeToolCall((ToolCallRequest) data);
        } else {
            text = String.valueOf(data);
        }
        text = HitlTestLog.sanitize(text);
        return text.replace("\r\n", "\\n").replace("\n", "\\n").replace("\r", "\\n");
    }

    /**
     * 消息摘要：用于事件流中回显 HitlMessage 载荷
     */
    public static String summarizeMessage(HitlMessage msg) {
        if (msg == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(msg.getType()).append("] ");
        String text = extractMessageText(msg);
        sb.append(abbreviate(text, 180));
        if (msg.getAssistant() != null) {
            List<ToolCallRequest> calls = msg.getAssistant().getToolCallRequestList();
            if (calls != null && !calls.isEmpty()) {
                sb.append(" toolCalls=[");
                for (int i = 0; i < calls.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(summarizeToolCall(calls.get(i)));
                }
                sb.append(']');
            }
        }
        return sb.toString();
    }

    /**
     * 工具调用摘要
     */
    public static String summarizeToolCall(ToolCallRequest call) {
        if (call == null) {
            return "null";
        }
        String args = call.getArguments() == null ? "" : call.getArguments();
        return call.getName() + "(id=" + call.getId() + ", args=" + abbreviate(args, 120) + ")";
    }

    /**
     * 消息在对话记录中的角色标签
     */
    public static String describeMessageRole(HitlMessage msg) {
        if (msg == null || msg.getType() == null) {
            return "未知";
        }
        String type = msg.getType();
        if (HitlMessage.Type.user.equals(type)) {
            return "用户";
        }
        if (HitlMessage.Type.assistant.equals(type)) {
            return "助手";
        }
        if (HitlMessage.Type.system.equals(type)) {
            return "系统";
        }
        if (HitlMessage.Type.tool.equals(type)) {
            StringBuilder sb = new StringBuilder("工具结果");
            if (msg.getTool() != null) {
                if (msg.getTool().getRequest() != null && msg.getTool().getRequest().getName() != null) {
                    sb.append(" · ").append(msg.getTool().getRequest().getName());
                }
                if (msg.getTool().getId() != null) {
                    sb.append(" · id=").append(msg.getTool().getId());
                }
            }
            return sb.toString();
        }
        if (HitlMessage.Type.summary.equals(type)) {
            return "总结指令";
        }
        return type;
    }

    /**
     * 消息在对话记录中的完整正文（助手消息附带思考与工具调用明细）
     */
    public static String describeMessageText(HitlMessage msg) {
        if (msg == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        String text = extractMessageText(msg);
        AssistantMessage assistant = msg.getAssistant();
        if (assistant != null) {
            if (assistant.getThinking() != null && !assistant.getThinking().trim().isEmpty()) {
                sb.append("【思考】\n").append(assistant.getThinking()).append("\n\n");
            }
            if (!text.isEmpty()) {
                sb.append(text);
            }
            appendToolCallDetail(sb, assistant.getToolCallRequestList());
        } else if (!text.isEmpty()) {
            sb.append(text);
        }
        return sb.toString();
    }

    protected static void appendToolCallDetail(StringBuilder sb, List<ToolCallRequest> calls) {
        if (calls == null || calls.isEmpty()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append("\n\n");
        }
        sb.append("工具调用：");
        for (ToolCallRequest call : calls) {
            if (call == null) {
                continue;
            }
            sb.append("\n  · 工具：").append(call.getName());
            sb.append("\n    参数：").append(call.getArguments());
            sb.append("\n    id：").append(call.getId());
        }
    }

    /**
     * 提取消息文本（未知类型或空值返回空串）
     */
    public static String extractMessageText(HitlMessage msg) {
        if (msg == null) {
            return "";
        }
        AiMessage aiMsg = msg.toAiMessage();
        if (aiMsg == null || aiMsg.text() == null) {
            return "";
        }
        return aiMsg.text();
    }

    /**
     * 运行状态对应的展示颜色
     */
    public static Color statusColor(String status) {
        if (HitlAgentSession.RunStatus.running.equals(status)) {
            return ModernUi.COLOR_PRIMARY;
        }
        if (HitlAgentSession.RunStatus.finish.equals(status)) {
            return COLOR_ASSISTANT;
        }
        if (HitlAgentSession.RunStatus.approval.equals(status)) {
            return COLOR_WARN;
        }
        if (HitlAgentSession.RunStatus.summary_done.equals(status)) {
            return COLOR_SUMMARY;
        }
        if (HitlAgentSession.RunStatus.error.equals(status)) {
            return COLOR_ERROR;
        }
        if (HitlAgentSession.RunStatus.limited.equals(status)
                || HitlAgentSession.RunStatus.interrupted.equals(status)) {
            return COLOR_WARN;
        }
        return ModernUi.COLOR_TEXT_SECONDARY;
    }

    /**
     * 格式化结构化输出结果 JSON
     */
    public static String formatStructureResult(HitlAgent agent, HitlAgentSession session) {
        if (session == null) {
            return "暂无结构化结果。\n开启“结构化输出(DateVo)”并新建会话后，提问“现在几点了？”即可验证。";
        }
        if (session.structureResult() == null) {
            return "暂无结构化结果。\n当前 runStatus=" + session.getRunStatus()
                    + "\n若本会话未启用结构化输出，请勾选配置项后重新新建会话。";
        }
        if (agent == null || agent.resolveRuntime(session).jsonSerializer() == null) {
            return String.valueOf(session.structureResult());
        }
        try {
            return agent.resolveRuntime(session).jsonSerializer().serialize(session.structureResult());
        } catch (Throwable e) {
            return String.valueOf(session.structureResult()) + "\n序列化失败: " + e.getClass().getName() + ": " + e.getMessage();
        }
    }

    /**
     * 格式化会话诊断信息面板
     */
    public static String formatDiagnostics(HitlAgent agent, HitlAgentSession session) {
        StringBuilder sb = new StringBuilder();
        sb.append("环境变量检测（仅显示是否设置）:\n");
        appendEnvState(sb, "DASHSCOPE_OPENAI_URL");
        appendEnvState(sb, "DASHSCOPE_API_KEY");
        sb.append('\n');
        if (session == null) {
            sb.append("会话状态: 未创建\n");
            return sb.toString();
        }
        appendSessionSummary(sb, session);
        appendContextSummary(sb, session.getContext());
        sb.append("\n结构化结果:\n").append(formatStructureResult(agent, session)).append('\n');
        return sb.toString();
    }

    protected static void appendSessionSummary(StringBuilder sb, HitlAgentSession session) {
        sb.append("会话状态:\n");
        sb.append("  sessionId = ").append(session.getSessionId()).append('\n');
        sb.append("  runStatus = ").append(session.getRunStatus()).append('\n');
        sb.append("  errorMessage = ").append(session.getErrorMessage()).append('\n');
        sb.append("  activeAction = ").append(session.getActiveAction()).append('\n');
        sb.append("  running = ").append(session.isRunning()).append('\n');
        sb.append("  currentInferCount = ").append(session.getCurrentInferCount()).append('\n');
        sb.append("  currentToolCallCount = ").append(session.getCurrentToolCallCount()).append('\n');
        sb.append("  消息数 = ").append(sizeOf(session.getMessageList()))
                .append(", 归档数 = ").append(sizeOf(session.historyMessages()))
                .append(", 待投递数 = ").append(sizeOf(session.pendingMessages()))
                .append(", 事件序号 = ").append(session.getEventSeq()).append('\n');
        sb.append("  LRU工具 = ").append(session.getLruToolNames()).append('\n');
        sb.append("  工具快照数 = ").append(sizeOf(session.getToolList())).append('\n');
        List<ToolDefinition> tools = session.getToolList();
        if (tools != null && !tools.isEmpty()) {
            sb.append("  工具快照: ");
            for (int i = 0; i < tools.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                ToolDefinition def = tools.get(i);
                sb.append(def == null ? "null" : def.getName());
            }
            sb.append('\n');
        }
    }

    protected static void appendContextSummary(StringBuilder sb, HitlAgentContext ctx) {
        if (ctx == null) {
            sb.append("\n控制面配置: 无\n");
            return;
        }
        sb.append("\n控制面配置:\n");
        sb.append("  enableTools = ").append(ctx.isEnableTools()).append('\n');
        sb.append("  enableParallelToolCalls = ").append(ctx.isEnableParallelToolCalls()).append('\n');
        sb.append("  toolCallApprovalStrategy = ")
                .append(ctx.getToolCallApprovalStrategy() == null
                        ? "默认(AnyTagAllow AUTO)"
                        : ctx.getToolCallApprovalStrategy().getClass().getName())
                .append('\n');
        sb.append("  enableLruTools = ").append(ctx.isEnableLruTools())
                .append(", enableSkills = ").append(ctx.isEnableSkills())
                .append(", enableRags = ").append(ctx.isEnableRags()).append('\n');
        sb.append("  enableEchoRequestPayload = ").append(ctx.isEnableEchoRequestPayload()).append('\n');
        sb.append("  enableStructureResult = ").append(ctx.isEnableStructureResult())
                .append(", structureResultType = ")
                .append(ctx.getStructureResultType() == null ? "null" : ctx.getStructureResultType().getName())
                .append('\n');
        sb.append("  maxInferCount = ").append(ctx.getMaxInferCount())
                .append(", maxToolCallCount = ").append(ctx.getMaxToolCallCount())
                .append(", maxHistoryCount = ").append(ctx.getMaxHistoryCount()).append('\n');
    }

    protected static void appendEnvState(StringBuilder sb, String name) {
        String value = System.getProperty(name);
        if (value == null || value.isEmpty()) {
            value = System.getenv(name);
        }
        sb.append("  ").append(name).append(" = ")
                .append(value == null || value.isEmpty() ? "未设置" : "已设置")
                .append('\n');
    }

    public static int sizeOf(List<?> list) {
        return list == null ? 0 : list.size();
    }

    /**
     * 文本截断：超出最大长度时追加省略标记
     */
    public static String abbreviate(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        if (maxLength <= 0 || text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength) + "...(truncated)";
    }
}
