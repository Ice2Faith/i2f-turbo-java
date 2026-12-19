package i2f.springboot.ops.agent.support;

import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.event.HitlAgentEvent;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.springboot.ops.agent.data.*;
import i2f.springboot.ops.agent.service.AgentActiveRun;
import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基座事件 -> 前端 SSE 协议桥接器（基座消息语义）
 * <p>
 * 每个请求创建一个实例，订阅到临时 {@code HitlAgentSession} 的事件回调上，
 * 将基座 {@link HitlAgentEventType} 事件转换为前端可识别的
 * {@code OpsSecureReturn} 加密/明文信封事件，通过 {@link SseSecureWriter} 串行写出。
 * <p>
 * 说明：流式分片、usage、助手消息、工具消息等直接透传基座消息语义对象；
 * 基座不产生的事件（{@code echo_truth_sync}、{@code echo_attach_files}、{@code echo_async_tasks}、
 * {@code echo_session_records_map}）由适配层在收尾阶段补发。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc 基座事件到前端协议桥接器
 */
@Slf4j
public class AgentEventBridge {

    private final AgentActiveRun run;
    private final AgentMessageConverter converter;
    private final String model;

    /**
     * 工具调用 id -> 工具调用请求（用于 echo_tool 回显时补齐 function 信息）
     */
    private final Map<String, ToolCallRequest> toolCallMap = new ConcurrentHashMap<>();

    /**
     * 本轮是否已在流式分片中发送过 usage，避免 ASSISTANT 事件重复补发
     */
    private volatile boolean usageSentInCurrentRound = false;

    /**
     * 创建事件桥接器
     *
     * @param run       当前请求的运行上下文
     * @param converter 消息转换器
     * @param model     本次请求模型名称
     * @throws IllegalArgumentException run 或 converter 为 null 时抛出
     */
    public AgentEventBridge(AgentActiveRun run, AgentMessageConverter converter, String model) {
        if (run == null) {
            throw new IllegalArgumentException("run must not be null!");
        }
        if (converter == null) {
            throw new IllegalArgumentException("converter must not be null!");
        }
        this.run = run;
        this.converter = converter;
        this.model = model;
    }

    /**
     * 处理单条基座事件（被 session.onEvent 回调，异常隔离不向上抛出）
     */
    public void handle(HitlAgentEvent event) {
        if (event == null || event.getType() == null) {
            return;
        }
        SseSecureWriter writer = run.getWriter();
        if (writer == null || writer.isClosed()) {
            return;
        }
        try {
            dispatch(event, writer);
        } catch (Throwable e) {
            log.warn("handle hitl event error, type=" + event.getType() + ", " + e.getMessage(), e);
        }
    }

    protected void dispatch(HitlAgentEvent event, SseSecureWriter writer) {
        String type = event.getType();
        Object data = event.getData();
        switch (type) {
            case HitlAgentEventType.ECHO_PROGRESS:
                handleProgress(data, writer);
                break;
            case HitlAgentEventType.ECHO_SYSTEM_INJECT:
            case HitlAgentEventType.ECHO_SKILL:
            case HitlAgentEventType.ECHO_DYNAMIC_TOOL:
                handleSystemInject(type, data, writer);
                break;
            case HitlAgentEventType.ECHO_LRU_TOOLS:
                writer.sendObject(data, AgentEventTypes.ECHO_LRU_TOOLS);
                break;
            case HitlAgentEventType.DEFINITION_TOOL:
                handleDefinitionTool(data, writer);
                break;
            case HitlAgentEventType.REQUEST_TOOL:
                handleRequestTool(data, writer);
                break;
            case HitlAgentEventType.ECHO_TOOL:
                handleEchoTool(data, writer);
                break;
            case HitlAgentEventType.TOOL:
                handleTool(data, writer);
                break;
            case HitlAgentEventType.ECHO_ASSISTANT_DELTA:
                handleAssistantDelta(data, writer);
                break;
            case HitlAgentEventType.ASSISTANT:
                handleAssistant(data, writer);
                break;
            case HitlAgentEventType.ECHO_INTERJECT:
                handleInterject(data, writer);
                break;
            case HitlAgentEventType.ECHO_RECYCLE_MAP:
                writer.sendObject(data, AgentEventTypes.ECHO_RECYCLE_MAP);
                break;
            case HitlAgentEventType.ECHO_REQUEST_PAYLOAD:
                handleRequestPayload(data, writer);
                break;
            case HitlAgentEventType.ECHO_ERROR:
                writer.sendError(String.valueOf(data));
                break;
            case HitlAgentEventType.ACTION_APPROVAL_REQUIRED:
                handleApprovalRequired(data, writer);
                break;
            case HitlAgentEventType.ACTION_RUN_STATUS:
                writer.sendObject(String.valueOf(data), AgentEventTypes.ACTION_RUN_STATUS);
                break;
            case HitlAgentEventType.ACTION_SUMMARY_DONE:
                handleSummaryDone(data, writer);
                break;
            default:
                log.debug("ignore hitl event type: {}", type);
                break;
        }
    }

    protected void handleProgress(Object data, SseSecureWriter writer) {
        writer.sendObject(data == null ? "" : String.valueOf(data), AgentEventTypes.ECHO_PROGRESS);
    }

    protected void handleSystemInject(String eventType, Object data, SseSecureWriter writer) {
        String text = extractSystemText(data);
        // 基座 HitlPromptInjector 统一发射 echo_system_inject，优先消费预构建的 AiMessageVo 载体直接回显
        if (HitlAgentEventType.ECHO_SYSTEM_INJECT.equals(eventType)) {
            AiMessageVo prompted = pollPromptMessage(text);
            if (prompted != null) {
                writer.sendObject(prompted, prompted.getType());
                return;
            }
        }
        SystemMessage system = new SystemMessage(text);
        AiMessageVo vo = AgentMessageConverter.buildSystemEventVo(eventType, system);
        writer.sendObject(vo, eventType);
    }

    /**
     * 取出下一条预构建的提示词消息载体（由 {@link AgentPromptInjector} 按基座发射顺序写入 session.extensions）
     * <p>
     * 仅当队首载体与当前回显文本一致时才消费，避免其他来源的 echo_system_inject（如主动 RAG/技能推荐）
     * 误消费提示词载体。
     */
    protected AiMessageVo pollPromptMessage(String text) {
        if (text == null) {
            return null;
        }
        HitlAgentSession session = run.getSession();
        if (session == null) {
            return null;
        }
        Object messages = session.getExtension(AgentPromptInjector.SESSION_EXT_PROMPT_MESSAGES);
        if (!(messages instanceof Queue)) {
            return null;
        }
        Queue<?> queue = (Queue<?>) messages;
        Object head = queue.peek();
        if (!(head instanceof AiMessageVo)) {
            return null;
        }
        AiMessageVo vo = (AiMessageVo) head;
        SystemMessage system = AgentMessageConverter.extractSystemEventMessage(vo);
        String queuedText = system == null ? null : system.getText();
        if (!text.equals(queuedText)) {
            return null;
        }
        queue.poll();
        return vo;
    }

    protected String extractSystemText(Object data) {
        if (data instanceof HitlMessage) {
            HitlMessage msg = (HitlMessage) data;
            if (msg.getSystem() == null) {
                return null;
            }
            return msg.getSystem().getText();
        }
        if (data instanceof SystemMessage) {
            return ((SystemMessage) data).getText();
        }
        return data == null ? null : String.valueOf(data);
    }

    protected void handleDefinitionTool(Object data, SseSecureWriter writer) {
        if (!(data instanceof ToolDefinition)) {
            return;
        }
        AiToolDefinitionDto dto = converter.toToolDefinitionDto((ToolDefinition) data);
        if (dto == null) {
            return;
        }
        writer.sendObject(dto, AgentEventTypes.DEFINITION_TOOL);
    }

    protected void handleRequestTool(Object data, SseSecureWriter writer) {
        if (!(data instanceof ToolCallRequest)) {
            return;
        }
        ToolCallRequest call = ((ToolCallRequest) data).copy();
        if (call.getId() != null) {
            toolCallMap.put(call.getId(), call);
        }
        AiRequestToolMessage requestTool = new AiRequestToolMessage(call);
        AiMessageVo vo = converter.buildMessageVo(AgentEventTypes.REQUEST_TOOL);
        vo.setRequest_tool(requestTool);
        writer.sendObject(vo, AgentEventTypes.REQUEST_TOOL);
    }

    protected void handleEchoTool(Object data, SseSecureWriter writer) {
        ToolMessage toolMessage = extractToolMessage(data);
        if (toolMessage == null) {
            return;
        }
        ToolMessage msg = new ToolMessage(toolMessage.getId(), toolMessage.getText());
        ToolCallRequest call = resolveToolCall(toolMessage);
        AiEchoToolMessage echo = new AiEchoToolMessage(msg, call);
        echo.createText();
        AiMessageVo vo = converter.buildMessageVo(AgentEventTypes.ECHO_TOOL);
        vo.setEcho_tool(echo);
        writer.sendObject(vo, AgentEventTypes.ECHO_TOOL);
    }

    protected void handleTool(Object data, SseSecureWriter writer) {
        ToolMessage toolMessage = extractToolMessage(data);
        if (toolMessage == null) {
            return;
        }
        ToolMessage msg = new ToolMessage(toolMessage.getId(), toolMessage.getText());
        if (toolMessage.getRequest() != null) {
            msg.setRequest(toolMessage.getRequest().copy());
        }
        AiMessageVo vo = converter.buildMessageVo(AgentEventTypes.TOOL);
        vo.setTool(msg);
        writer.sendObject(vo, AgentEventTypes.TOOL);
    }

    protected ToolMessage extractToolMessage(Object data) {
        if (data instanceof HitlMessage) {
            return ((HitlMessage) data).getTool();
        }
        if (data instanceof ToolMessage) {
            return (ToolMessage) data;
        }
        return null;
    }

    /**
     * 解析工具调用请求：优先取工具消息自带的 request，其次按 call_id 查已发出的 request_tool 映射
     */
    protected ToolCallRequest resolveToolCall(ToolMessage toolMessage) {
        if (toolMessage.getRequest() != null) {
            return toolMessage.getRequest().copy();
        }
        if (toolMessage.getId() != null) {
            ToolCallRequest call = toolCallMap.get(toolMessage.getId());
            if (call != null) {
                return call;
            }
        }
        ToolCallRequest empty = new ToolCallRequest();
        empty.setName("");
        empty.setArguments("");
        return empty;
    }

    protected void handleAssistantDelta(Object data, SseSecureWriter writer) {
        if (!(data instanceof AssistantMessageChunk)) {
            return;
        }
        AssistantMessageChunk chunk = (AssistantMessageChunk) data;
        if (hasUsage(chunk.getUsage())) {
            usageSentInCurrentRound = true;
        }
        writer.sendObject(chunk, AgentEventTypes.ASSISTANT);
    }

    protected void handleAssistant(Object data, SseSecureWriter writer) {
        if (!(data instanceof HitlMessage)) {
            return;
        }
        HitlMessage msg = (HitlMessage) data;
        AssistantMessage assistant = msg.getAssistant();
        if (assistant == null) {
            return;
        }
        AiUsage usage = normalizeUsage(assistant.getUsage());
        if (!usageSentInCurrentRound && usage != null) {
            writer.sendObject(usage, AgentEventTypes.ECHO_USAGE);
        }
        usageSentInCurrentRound = false;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", AgentEventTypes.ASSISTANT_DONE);
        // 使用 copy 脱敏 transient rawMessage，避免被 Jackson 序列化透传
        payload.put("assistant", assistant.copy());
        payload.put("usage", usage);
        writer.sendObject(payload, AgentEventTypes.ASSISTANT_DONE);
    }

    protected boolean hasUsage(AiUsage usage) {
        return normalizeUsage(usage) != null;
    }

    /**
     * 规范化 usage：全空返回 null，否则仅保留 inputTokens/outputTokens/totalTokens
     */
    protected AiUsage normalizeUsage(AiUsage usage) {
        if (usage == null) {
            return null;
        }
        if (usage.getInputTokens() == null
                && usage.getOutputTokens() == null
                && usage.getTotalTokens() == null) {
            return null;
        }
        AiUsage ret = new AiUsage();
        ret.setInputTokens(usage.getInputTokens());
        ret.setOutputTokens(usage.getOutputTokens());
        ret.setTotalTokens(usage.getTotalTokens());
        return ret;
    }

    protected void handleInterject(Object data, SseSecureWriter writer) {
        if (!(data instanceof HitlMessage)) {
            return;
        }
        HitlMessage msg = (HitlMessage) data;
        AiMessageVo vo = run.findInterjectMessageVo(msg);
        if (vo == null) {
            vo = toMessageVo(msg);
        }
        if (vo == null) {
            return;
        }
        writer.sendObject(vo, AgentEventTypes.ECHO_INTERJECT);
    }

    /**
     * 兜底：当插话消息未登记原始 VO 时，按 HitlMessage 反向构建一个前端消息 VO
     */
    protected AiMessageVo toMessageVo(HitlMessage msg) {
        if (msg == null || msg.getType() == null) {
            return null;
        }
        AiMessageVo vo = new AiMessageVo();
        vo.setType(msg.getType());
        if (msg.getUser() != null) {
            UserMessage user = new UserMessage(msg.getUser().getText());
            user.setFiles(msg.getUser().getFiles());
            vo.setUser(user);
        } else if (msg.getSystem() != null) {
            vo.setSystem(new SystemMessage(msg.getSystem().getText()));
        } else if (msg.getAssistant() != null) {
            vo.setAssistant(msg.getAssistant().copy());
        } else if (msg.getTool() != null) {
            vo.setTool(msg.getTool().copy());
        }
        return vo;
    }

    protected void handleRequestPayload(Object data, SseSecureWriter writer) {
        if (!(data instanceof AiRequest)) {
            return;
        }
        Map<String, Object> payload = converter.toRequestPayload((AiRequest) data, model);
        writer.sendObject(payload, AgentEventTypes.ECHO_REQUEST_PAYLOAD);
    }

    protected void handleApprovalRequired(Object data, SseSecureWriter writer) {
        if (!(data instanceof Map)) {
            return;
        }
        Map<?, ?> map = (Map<?, ?>) data;
        Object toolCallsObj = map.get("toolCalls");
        Object approvalsObj = map.get("approvals");

        List<ToolCallRequest> toolCalls = new ArrayList<>();
        Map<String, ToolCallRequest> callMap = new HashMap<>();
        if (toolCallsObj instanceof List) {
            for (Object item : (List<?>) toolCallsObj) {
                if (!(item instanceof ToolCallRequest)) {
                    continue;
                }
                ToolCallRequest call = ((ToolCallRequest) item).copy();
                toolCalls.add(call);
                if (call.getId() != null) {
                    callMap.put(call.getId(), call);
                }
            }
        }

        List<AiToolCallApprovalDto> approvals = new ArrayList<>();
        if (approvalsObj instanceof List) {
            for (Object item : (List<?>) approvalsObj) {
                if (!(item instanceof HitlToolCallApproval)) {
                    continue;
                }
                HitlToolCallApproval approval = (HitlToolCallApproval) item;
                AiToolCallApprovalDto dto = new AiToolCallApprovalDto();
                dto.setId(approval.getId());
                ToolCallRequest call = callMap.get(approval.getId());
                dto.setName(call == null ? null : call.getName());
                dto.setReject(approval.isReject());
                dto.setRejectReason(approval.getRejectReason());
                approvals.add(dto);
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", AgentEventTypes.ACTION_APPROVAL_REQUIRED);
        payload.put("toolCalls", toolCalls);
        payload.put("approvals", approvals);
        writer.sendObject(payload, AgentEventTypes.ACTION_APPROVAL_REQUIRED);
    }

    protected void handleSummaryDone(Object data, SseSecureWriter writer) {
        if (!(data instanceof HitlMessage)) {
            return;
        }
        AssistantMessage assistant = ((HitlMessage) data).getAssistant();
        if (assistant == null) {
            return;
        }
        writer.sendObject(assistant.copy(), AgentEventTypes.ACTION_SUMMARY_DONE);
    }
}
