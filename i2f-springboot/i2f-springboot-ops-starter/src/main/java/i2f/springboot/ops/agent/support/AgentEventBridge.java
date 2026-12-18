package i2f.springboot.ops.agent.support;

import i2f.ai.rest.openai.model.data.*;
import i2f.ai.rest.openai.model.data.chunk.OpenAiCompletionChunkRespDto;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.event.HitlAgentEvent;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.springboot.ops.agent.data.AgentEventTypes;
import i2f.springboot.ops.agent.service.AgentActiveRun;
import i2f.springboot.ops.openai.data.OpenAiMessageVo;
import i2f.springboot.ops.openai.data.OpenAiToolApprovalDto;
import i2f.springboot.ops.openai.data.OpenAiToolDefinitionDto;
import i2f.springboot.ops.openai.data.message.EchoOpenAiToolMessage;
import i2f.springboot.ops.openai.data.message.RequestOpenAiToolMessage;
import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基座事件 -> 前端 SSE 协议桥接器
 * <p>
 * 每个请求创建一个实例，订阅到临时 {@code HitlAgentSession} 的事件回调上，
 * 将基座 {@link HitlAgentEventType} 事件转换为前端可识别的
 * {@code OpsSecureReturn} 加密/明文信封事件，通过 {@link SseSecureWriter} 串行写出。
 * <p>
 * 说明：与基座事件一致的部分直接透传；基座不产生的事件（如 truth_sync、attach_files）
 * 由适配层在收尾阶段补发，避免重复。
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
     * 工具调用 id -> 调用函数（用于 echo_tool 回显时补齐 function 信息）
     */
    private final Map<String, OpenAiToolCallFunction> toolCallFunctionMap = new ConcurrentHashMap<>();

    /**
     * 本轮是否已在流式分片中发送过 usage，避免 ASSISTANT 事件重复补发
     */
    private volatile boolean usageSentInCurrentRound = false;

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
        // 基座 HitlPromptInjector 统一发射 echo_system_inject，按内容映射还原前端协议细分事件
        if (HitlAgentEventType.ECHO_SYSTEM_INJECT.equals(eventType)) {
            String mappedType = resolvePromptEventType(text);
            if (mappedType != null && !mappedType.isEmpty()) {
                eventType = mappedType;
            }
        }
        OpenAiSystemMessage system = new OpenAiSystemMessage(text);
        OpenAiMessageVo vo = converter.buildMessageVo(eventType);
        if (HitlAgentEventType.ECHO_SYSTEM_INJECT.equals(eventType)) {
            vo.setEcho_system_inject(system);
        } else if (HitlAgentEventType.ECHO_SKILL.equals(eventType)) {
            vo.setEcho_skill(system);
        } else if (HitlAgentEventType.ECHO_DYNAMIC_TOOL.equals(eventType)) {
            vo.setEcho_dynamic_tool(system);
        } else if (AgentEventTypes.ECHO_TRUTH_CONTENT.equals(eventType)) {
            vo.setEcho_truth_content(system);
        } else if (AgentEventTypes.ECHO_LOOP_ENGINEERING.equals(eventType)) {
            vo.setEcho_loop_engineering(system);
        } else if (AgentEventTypes.ECHO_TRUTH_PROMPT.equals(eventType)) {
            vo.setEcho_truth_prompt(system);
        }
        writer.sendObject(vo, eventType);
    }

    /**
     * 查找注入提示词对应的前端细分事件类型（由 {@link AgentPromptInjector} 写入 session.extensions）
     */
    protected String resolvePromptEventType(String text) {
        if (text == null) {
            return null;
        }
        HitlAgentSession session = run.getSession();
        if (session == null) {
            return null;
        }
        Map<String, Object> extensions = session.getExtensions();
        if (extensions == null) {
            return null;
        }
        Object eventTypes = extensions.get(AgentPromptInjector.SESSION_EXT_PROMPT_EVENT_TYPES);
        if (!(eventTypes instanceof Map)) {
            return null;
        }
        Object eventType = ((Map<?, ?>) eventTypes).get(text);
        return eventType == null ? null : String.valueOf(eventType);
    }

    protected String extractSystemText(Object data) {
        if (!(data instanceof HitlMessage)) {
            return data == null ? null : String.valueOf(data);
        }
        HitlMessage msg = (HitlMessage) data;
        if (msg.getSystem() == null) {
            return null;
        }
        return msg.getSystem().getText();
    }

    protected void handleDefinitionTool(Object data, SseSecureWriter writer) {
        if (!(data instanceof ToolDefinition)) {
            return;
        }
        OpenAiToolDefinitionDto dto = converter.toToolDefinitionDto((ToolDefinition) data);
        if (dto == null) {
            return;
        }
        writer.sendObject(dto, AgentEventTypes.DEFINITION_TOOL);
    }

    protected void handleRequestTool(Object data, SseSecureWriter writer) {
        if (!(data instanceof ToolCallRequest)) {
            return;
        }
        OpenAiToolCall call = converter.toOpenAiToolCall((ToolCallRequest) data);
        if (call == null) {
            return;
        }
        if (call.getId() != null && call.getFunction() != null) {
            toolCallFunctionMap.put(call.getId(), call.getFunction());
        }
        RequestOpenAiToolMessage requestTool = new RequestOpenAiToolMessage(call);
        OpenAiMessageVo vo = converter.buildMessageVo(AgentEventTypes.REQUEST_TOOL);
        vo.setRequest_tool(requestTool);
        writer.sendObject(vo, AgentEventTypes.REQUEST_TOOL);
    }

    protected void handleEchoTool(Object data, SseSecureWriter writer) {
        ToolMessage toolMessage = extractToolMessage(data);
        if (toolMessage == null) {
            return;
        }
        OpenAiToolMessage oaiToolMsg = new OpenAiToolMessage(toolMessage.getId(), toolMessage.getText());
        OpenAiToolCallFunction function = resolveToolFunction(toolMessage);
        EchoOpenAiToolMessage echo = new EchoOpenAiToolMessage(oaiToolMsg, function);
        echo.createContent();
        OpenAiMessageVo vo = converter.buildMessageVo(AgentEventTypes.ECHO_TOOL);
        vo.setEcho_tool(echo);
        writer.sendObject(vo, AgentEventTypes.ECHO_TOOL);
    }

    protected void handleTool(Object data, SseSecureWriter writer) {
        ToolMessage toolMessage = extractToolMessage(data);
        if (toolMessage == null) {
            return;
        }
        OpenAiToolMessage oaiToolMsg = new OpenAiToolMessage(toolMessage.getId(), toolMessage.getText());
        OpenAiMessageVo vo = converter.buildMessageVo(AgentEventTypes.TOOL);
        vo.setTool(oaiToolMsg);
        writer.sendObject(vo, AgentEventTypes.TOOL);
    }

    protected ToolMessage extractToolMessage(Object data) {
        if (!(data instanceof HitlMessage)) {
            return null;
        }
        HitlMessage msg = (HitlMessage) data;
        return msg.getTool();
    }

    /**
     * 解析工具函数信息：优先取工具消息自带的 request，其次按 call_id 查已发出的 request_tool 映射
     */
    protected OpenAiToolCallFunction resolveToolFunction(ToolMessage toolMessage) {
        if (toolMessage.getRequest() != null) {
            OpenAiToolCallFunction function = converter.toToolCallFunction(toolMessage.getRequest());
            if (function != null) {
                return function;
            }
        }
        if (toolMessage.getId() != null) {
            OpenAiToolCallFunction function = toolCallFunctionMap.get(toolMessage.getId());
            if (function != null) {
                return function;
            }
        }
        return converter.newToolCallFunction("", "");
    }

    protected void handleAssistantDelta(Object data, SseSecureWriter writer) {
        if (!(data instanceof AssistantMessageChunk)) {
            return;
        }
        AssistantMessageChunk chunk = (AssistantMessageChunk) data;
        OpenAiCompletionChunkRespDto chunkDto = converter.toCompletionChunk(chunk, model);
        if (chunkDto == null) {
            return;
        }
        if (converter.toCompletionUsage(chunk.getUsage()) != null) {
            usageSentInCurrentRound = true;
        }
        writer.sendObject(chunkDto, AgentEventTypes.ASSISTANT);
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
        OpenAiCompletionUsage usage = converter.toCompletionUsage(assistant.getUsage());
        if (!usageSentInCurrentRound && usage != null) {
            writer.sendObject(usage, AgentEventTypes.ECHO_USAGE);
        }
        usageSentInCurrentRound = false;

        OpenAiAssistantMessage openAiAssistant = converter.toOpenAiAssistantMessage(assistant);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", AgentEventTypes.ASSISTANT_DONE);
        payload.put("assistant", openAiAssistant);
        payload.put("usage", usage);
        writer.sendObject(payload, AgentEventTypes.ASSISTANT_DONE);
    }

    protected void handleInterject(Object data, SseSecureWriter writer) {
        if (!(data instanceof HitlMessage)) {
            return;
        }
        HitlMessage msg = (HitlMessage) data;
        OpenAiMessageVo vo = run.findInterjectMessageVo(msg);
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
    protected OpenAiMessageVo toMessageVo(HitlMessage msg) {
        if (msg == null || msg.getType() == null) {
            return null;
        }
        OpenAiMessageVo vo = new OpenAiMessageVo();
        vo.setType(msg.getType());
        if (msg.getUser() != null) {
            vo.setUser(new OpenAiUserMessage(msg.getUser().getText()));
        } else if (msg.getSystem() != null) {
            vo.setSystem(new OpenAiSystemMessage(msg.getSystem().getText()));
        } else if (msg.getAssistant() != null) {
            vo.setAssistant(converter.toOpenAiAssistantMessage(msg.getAssistant()));
        } else if (msg.getTool() != null) {
            vo.setTool(new OpenAiToolMessage(msg.getTool().getId(), msg.getTool().getText()));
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

        List<OpenAiToolCall> toolCalls = new ArrayList<>();
        Map<String, OpenAiToolCallFunction> functionMap = new HashMap<>();
        if (toolCallsObj instanceof List) {
            for (Object item : (List<?>) toolCallsObj) {
                if (!(item instanceof ToolCallRequest)) {
                    continue;
                }
                OpenAiToolCall call = converter.toOpenAiToolCall((ToolCallRequest) item);
                if (call == null) {
                    continue;
                }
                toolCalls.add(call);
                if (call.getId() != null && call.getFunction() != null) {
                    functionMap.put(call.getId(), call.getFunction());
                }
            }
        }

        List<OpenAiToolApprovalDto> approvals = new ArrayList<>();
        if (approvalsObj instanceof List) {
            for (Object item : (List<?>) approvalsObj) {
                if (!(item instanceof HitlToolCallApproval)) {
                    continue;
                }
                HitlToolCallApproval approval = (HitlToolCallApproval) item;
                OpenAiToolApprovalDto dto = new OpenAiToolApprovalDto();
                dto.setTool_call_id(approval.getId());
                OpenAiToolCallFunction function = functionMap.get(approval.getId());
                dto.setFunctionName(function == null ? null : function.getName());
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
        writer.sendObject(converter.toOpenAiAssistantMessage(assistant), AgentEventTypes.ACTION_SUMMARY_DONE);
    }
}
