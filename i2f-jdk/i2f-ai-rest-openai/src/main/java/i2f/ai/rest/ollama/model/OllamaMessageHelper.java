package i2f.ai.rest.ollama.model;

import i2f.ai.rest.ollama.model.data.*;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.ai.std.model.stream.data.ToolCallRequestChunk;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;

import java.util.*;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:19
 * @desc Ollama 原生 /api/chat 协议与 AiMessage 之间的转换
 */
public class OllamaMessageHelper {
    protected static final IJsonSerializer JSON_SERIALIZER = new Json2Serializer();
    /**
     * Ollama 原生协议的 tool_calls 不返回 id，这里为生成的 id 添加固定前缀
     */
    protected static final String TOOL_CALL_ID_PREFIX = "ollama_call_";

    public static List<OllamaMessage> toOllamaMessages(List<AiMessage> messageList) {
        List<OllamaMessage> ret = new ArrayList<>();
        if (messageList == null) {
            return ret;
        }
        // 记录 assistant 消息中的工具调用 id -> name 映射，用于后续 tool 消息关联工具名称
        Map<String, String> toolCallNameMap = new HashMap<>();
        for (AiMessage item : messageList) {
            if (item == null) {
                continue;
            }
            if (item instanceof UserMessage) {
                ret.add(toOllamaUserMessage((UserMessage) item));
            } else if (item instanceof SystemMessage) {
                ret.add(toOllamaSystemMessage((SystemMessage) item));
            } else if (item instanceof AssistantMessage) {
                AssistantMessage msg = (AssistantMessage) item;
                ret.add(toOllamaAssistantMessage(msg));
                collectToolCallNames(msg, toolCallNameMap);
            } else if (item instanceof ToolMessage) {
                ToolMessage msg = (ToolMessage) item;
                String toolName = resolveToolName(msg, toolCallNameMap);
                ret.add(toOllamaToolMessage(msg, toolName));
            } else {
                throw new IllegalArgumentException("un-support message type: " + item.getClass());
            }
        }
        return ret;
    }

    public static OllamaMessage toOllamaMessage(AiMessage item) {
        if (item == null) {
            return null;
        }
        if (item instanceof UserMessage) {
            return toOllamaUserMessage((UserMessage) item);
        } else if (item instanceof SystemMessage) {
            return toOllamaSystemMessage((SystemMessage) item);
        } else if (item instanceof AssistantMessage) {
            return toOllamaAssistantMessage((AssistantMessage) item);
        } else if (item instanceof ToolMessage) {
            ToolMessage msg = (ToolMessage) item;
            return toOllamaToolMessage(msg, resolveToolName(msg, new HashMap<>()));
        } else {
            throw new IllegalArgumentException("un-support message type: " + item.getClass());
        }
    }

    public static OllamaUserMessage toOllamaUserMessage(UserMessage msg) {
        return new OllamaUserMessage(msg.getText());
    }

    public static OllamaSystemMessage toOllamaSystemMessage(SystemMessage msg) {
        return new OllamaSystemMessage(msg.getText());
    }

    public static OllamaAssistantMessage toOllamaAssistantMessage(AssistantMessage msg) {
        OllamaAssistantMessage dto = new OllamaAssistantMessage(msg.getText());
        dto.setThinking(msg.getThinking());

        List<OllamaToolCall> toolCalls = new ArrayList<>();
        List<ToolCallRequest> toolCallRequestList = msg.getToolCallRequestList();
        if (toolCallRequestList != null) {
            for (ToolCallRequest toolCallRequest : toolCallRequestList) {
                if (toolCallRequest == null) {
                    continue;
                }
                OllamaToolCall toolCall = new OllamaToolCall();
                toolCall.setId(toolCallRequest.getId());
                Map<String, Object> arguments = parseArguments(toolCallRequest.getArguments(), toolCallRequest.getName());
                toolCall.setFunction(new OllamaToolCallFunction(toolCallRequest.getName(), arguments));
                toolCalls.add(toolCall);
            }
        }
        // Ollama 对空的 tool_calls 列表可能校验失败，这里为空时不设置
        if (!toolCalls.isEmpty()) {
            dto.setTool_calls(toolCalls);
        }
        return dto;
    }

    public static OllamaToolMessage toOllamaToolMessage(ToolMessage msg, String toolName) {
        return new OllamaToolMessage(msg.getText(), toolName);
    }

    public static AssistantMessage fromOllamaAssistantMessage(OllamaAssistantMessageRespDto msg) {
        return fromOllamaAssistantMessage(msg, null);
    }

    public static AssistantMessage fromOllamaAssistantMessage(OllamaAssistantMessageRespDto msg, OllamaChatRespDto resp) {
        AssistantMessage dto = new AssistantMessage(msg.getContent());
        dto.setThinking(msg.getThinking());
        dto.setRawMessage(msg);
        dto.setFinishReason(AssistantMessage.FinishReason.STOP);
        dto.setToolCallRequestList(new ArrayList<>());
        dto.setUsage(new AiUsage());

        if (resp != null) {
            // Ollama 原生协议将用量放在顶层字段：prompt_eval_count 为输入 token，eval_count 为输出 token
            Long inputTokens = resp.getPrompt_eval_count();
            Long outputTokens = resp.getEval_count();
            dto.getUsage().setInputTokens(inputTokens);
            dto.getUsage().setOutputTokens(outputTokens);
            if (inputTokens != null && outputTokens != null) {
                dto.getUsage().setTotalTokens(inputTokens + outputTokens);
            }
        }

        List<OllamaToolCall> toolCallList = msg.getTool_calls();
        if (toolCallList != null && !toolCallList.isEmpty()) {
            int index = 0;
            for (OllamaToolCall toolCallItem : toolCallList) {
                if (toolCallItem == null || toolCallItem.getFunction() == null) {
                    continue;
                }
                OllamaToolCallFunction function = toolCallItem.getFunction();
                ToolCallRequest toolCall = new ToolCallRequest();
                toolCall.setId(resolveToolCallId(toolCallItem, index));
                toolCall.setName(function.getName());
                toolCall.setArguments(toArgumentsJson(function.getArguments()));
                toolCall.setRawRequest(toolCallItem);
                dto.getToolCallRequestList().add(toolCall);
                index++;
            }
            if (!dto.getToolCallRequestList().isEmpty()) {
                dto.setFinishReason(AssistantMessage.FinishReason.TOOL_CALL);
            }
        }
        return dto;
    }

    /**
     * 将 Ollama 流式 NDJSON 的单个分片转换为统一的 AssistantMessageChunk
     * 注意：Ollama 的每个分片 message.content 是增量文本，直接作为打字机分片下发
     */
    public static AssistantMessageChunk fromOllamaChatChunk(OllamaChatRespDto resp) {
        AssistantMessageChunk chunk = new AssistantMessageChunk();
        chunk.setUsage(new AiUsage());
        if (resp == null) {
            return chunk;
        }

        OllamaAssistantMessageRespDto message = resp.getMessage();
        if (message != null) {
            chunk.setText(message.getContent());
            chunk.setThinking(message.getThinking());

            List<OllamaToolCall> toolCallList = message.getTool_calls();
            if (toolCallList != null && !toolCallList.isEmpty()) {
                int index = 0;
                for (OllamaToolCall toolCallItem : toolCallList) {
                    if (toolCallItem == null || toolCallItem.getFunction() == null) {
                        continue;
                    }
                    OllamaToolCallFunction function = toolCallItem.getFunction();
                    ToolCallRequestChunk toolCall = new ToolCallRequestChunk();
                    toolCall.setIndex(index);
                    toolCall.setId(resolveToolCallId(toolCallItem, index));
                    toolCall.setName(function.getName());
                    toolCall.setArguments(toArgumentsJson(function.getArguments()));
                    if (chunk.getToolCallRequestList() == null) {
                        chunk.setToolCallRequestList(new ArrayList<>());
                    }
                    chunk.getToolCallRequestList().add(toolCall);
                    index++;
                }
            }
        }

        // done_reason 仅在最后一个分片返回，例如 stop / length
        if (Boolean.TRUE.equals(resp.getDone())) {
            String doneReason = resp.getDone_reason();
            if (doneReason == null || doneReason.trim().isEmpty()) {
                doneReason = "stop";
            }
            chunk.setFinishReason(doneReason);
        }

        // Ollama 原生协议将用量放在顶层字段：prompt_eval_count 为输入 token，eval_count 为输出 token
        Long inputTokens = resp.getPrompt_eval_count();
        Long outputTokens = resp.getEval_count();
        chunk.getUsage().setInputTokens(inputTokens);
        chunk.getUsage().setOutputTokens(outputTokens);
        if (inputTokens != null && outputTokens != null) {
            chunk.getUsage().setTotalTokens(inputTokens + outputTokens);
        }
        return chunk;
    }

    /**
     * Ollama 原生协议不返回 id，这里生成一个稳定的占位 id，保证后续消息关联不出现空值
     */
    protected static String resolveToolCallId(OllamaToolCall toolCallItem, int index) {
        String id = toolCallItem.getId();
        if (id == null || id.trim().isEmpty()) {
            id = TOOL_CALL_ID_PREFIX + index;
        }
        return id;
    }

    public static AiMessage fromOllamaMessage(OllamaMessage item) {
        if (item == null) {
            return null;
        }
        if (item instanceof OllamaUserMessage) {
            OllamaUserMessage msg = (OllamaUserMessage) item;
            UserMessage dto = new UserMessage(msg.getContent());
            dto.setRawMessage(msg);
            return dto;
        } else if (item instanceof OllamaSystemMessage) {
            OllamaSystemMessage msg = (OllamaSystemMessage) item;
            SystemMessage dto = new SystemMessage(msg.getContent());
            dto.setRawMessage(msg);
            return dto;
        } else if (item instanceof OllamaAssistantMessage) {
            OllamaAssistantMessage msg = (OllamaAssistantMessage) item;
            AssistantMessage dto = new AssistantMessage(msg.getContent());
            dto.setThinking(msg.getThinking());
            dto.setRawMessage(msg);
            return dto;
        } else if (item instanceof OllamaAssistantMessageRespDto) {
            return fromOllamaAssistantMessage((OllamaAssistantMessageRespDto) item);
        } else if (item instanceof OllamaToolMessage) {
            OllamaToolMessage msg = (OllamaToolMessage) item;
            ToolMessage dto = new ToolMessage(msg.getContent());
            dto.setRawMessage(msg);
            return dto;
        } else {
            throw new IllegalArgumentException("un-support ollama message type: " + item.getClass());
        }
    }

    /**
     * 将内部工具调用参数（JSON 字符串）转换为 Ollama 原生协议要求的 JSON 对象
     */
    @SuppressWarnings("unchecked")
    protected static Map<String, Object> parseArguments(String arguments, String toolName) {
        Map<String, Object> ret = new LinkedHashMap<>();
        if (arguments == null || arguments.trim().isEmpty()) {
            return ret;
        }
        Object parsed;
        try {
            parsed = JSON_SERIALIZER.deserialize(arguments);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("invalid json arguments for ollama tool call [" + toolName + "]: " + arguments, e);
        }
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException("ollama tool call arguments must be a json object, tool [" + toolName + "], arguments: " + arguments);
        }
        ret.putAll((Map<String, Object>) parsed);
        return ret;
    }

    /**
     * 将 Ollama 原生协议返回的 JSON 对象参数转换为内部统一的 JSON 字符串
     */
    protected static String toArgumentsJson(Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return "{}";
        }
        return JSON_SERIALIZER.serialize(arguments);
    }

    protected static void collectToolCallNames(AssistantMessage msg, Map<String, String> toolCallNameMap) {
        List<ToolCallRequest> toolCallRequestList = msg.getToolCallRequestList();
        if (toolCallRequestList == null) {
            return;
        }
        for (ToolCallRequest toolCallRequest : toolCallRequestList) {
            if (toolCallRequest == null || toolCallRequest.getId() == null || toolCallRequest.getName() == null) {
                continue;
            }
            toolCallNameMap.put(toolCallRequest.getId(), toolCallRequest.getName());
        }
    }

    protected static String resolveToolName(ToolMessage msg, Map<String, String> toolCallNameMap) {
        if (msg.getRequest() != null && msg.getRequest().getName() != null && !msg.getRequest().getName().trim().isEmpty()) {
            return msg.getRequest().getName();
        }
        if (msg.getId() != null) {
            return toolCallNameMap.get(msg.getId());
        }
        return null;
    }
}
