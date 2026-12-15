package i2f.ai.rest.anthropic.model;

import i2f.ai.rest.anthropic.model.data.*;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;

import java.util.*;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:30
 * @desc Anthropic Messages 协议与 AiMessage 之间的转换
 */
public class AnthropicMessageHelper {
    protected static final IJsonSerializer JSON_SERIALIZER = new Json2Serializer();
    protected static final String TOOL_USE_ID_PREFIX = "toolu_call_";
    protected static final String BLOCK_FIELD_TYPE = "type";
    protected static final String BLOCK_FIELD_TEXT = "text";
    protected static final String BLOCK_FIELD_THINKING = "thinking";
    protected static final String BLOCK_FIELD_SIGNATURE = "signature";
    protected static final String BLOCK_FIELD_ID = "id";
    protected static final String BLOCK_FIELD_NAME = "name";
    protected static final String BLOCK_FIELD_INPUT = "input";
    protected static final String BLOCK_FIELD_TOOL_USE_ID = "tool_use_id";
    protected static final String BLOCK_FIELD_CONTENT = "content";

    /**
     * 提取所有 SystemMessage 合并为 Anthropic 顶层 system 字段
     */
    public static String toAnthropicSystem(List<AiMessage> messageList) {
        if (messageList == null || messageList.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (AiMessage item : messageList) {
            if (!(item instanceof SystemMessage)) {
                continue;
            }
            String text = ((SystemMessage) item).getText();
            if (text == null || text.isEmpty()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append("\n\n");
            }
            builder.append(text);
        }
        return builder.length() == 0 ? null : builder.toString();
    }

    public static List<AnthropicMessage> toAnthropicMessages(List<AiMessage> messageList) {
        List<AnthropicMessage> ret = new ArrayList<>();
        if (messageList == null) {
            return ret;
        }
        // 记录尚未匹配的 tool_use id，用于 tool 消息缺失 id 时按顺序补齐
        Deque<String> pendingToolUseIds = new ArrayDeque<>();
        int assistantIndex = 0;
        for (AiMessage item : messageList) {
            if (item == null) {
                continue;
            }
            if (item instanceof SystemMessage) {
                // system 消息由 toAnthropicSystem 单独提取，不进入 messages
                continue;
            } else if (item instanceof UserMessage) {
                List<Map<String, Object>> blocks = new ArrayList<>();
                String text = ((UserMessage) item).getText();
                if (text != null && !text.isEmpty()) {
                    blocks.add(textBlock(text));
                }
                appendMessage(ret, AnthropicConsts.USER, blocks);
            } else if (item instanceof AssistantMessage) {
                AssistantMessage msg = (AssistantMessage) item;
                List<Map<String, Object>> blocks = toAnthropicAssistantBlocks(msg, assistantIndex, pendingToolUseIds);
                appendMessage(ret, AnthropicConsts.ASSISTANT, blocks);
                assistantIndex++;
            } else if (item instanceof ToolMessage) {
                ToolMessage msg = (ToolMessage) item;
                String toolUseId = resolveToolUseId(msg, pendingToolUseIds);
                String content = msg.getText() == null ? "" : msg.getText();
                List<Map<String, Object>> blocks = new ArrayList<>();
                blocks.add(toolResultBlock(toolUseId, content));
                appendMessage(ret, AnthropicConsts.USER, blocks);
            } else {
                throw new IllegalArgumentException("un-support message type: " + item.getClass());
            }
        }
        return ret;
    }

    public static AssistantMessage fromAnthropicAssistantMessage(AnthropicMessageRespDto resp) {
        AssistantMessage dto = new AssistantMessage();
        dto.setRawMessage(resp);
        dto.setFinishReason(AssistantMessage.FinishReason.STOP);
        dto.setToolCallRequestList(new ArrayList<>());
        dto.setUsage(new AiUsage());

        AnthropicUsage usage = resp.getUsage();
        if (usage != null) {
            // Anthropic 的 input_tokens 不含缓存部分，这里将缓存读写 token 一并计入输入 token，与 OpenAI 口径保持一致
            Long inputTokens = sumNullable(usage.getInput_tokens(), usage.getCache_creation_input_tokens(), usage.getCache_read_input_tokens());
            Long outputTokens = usage.getOutput_tokens();
            dto.getUsage().setInputTokens(inputTokens);
            dto.getUsage().setOutputTokens(outputTokens);
            if (inputTokens != null && outputTokens != null) {
                dto.getUsage().setTotalTokens(inputTokens + outputTokens);
            }
        }

        StringBuilder textBuilder = new StringBuilder();
        StringBuilder thinkingBuilder = new StringBuilder();
        List<AnthropicContentBlock> blocks = resp.getContent();
        if (blocks != null) {
            int index = 0;
            for (AnthropicContentBlock block : blocks) {
                if (block == null || block.getType() == null) {
                    continue;
                }
                String type = block.getType();
                if (AnthropicConsts.CONTENT_TYPE_TEXT.equals(type)) {
                    if (block.getText() != null) {
                        textBuilder.append(block.getText());
                    }
                } else if (AnthropicConsts.CONTENT_TYPE_THINKING.equals(type)) {
                    if (block.getThinking() != null) {
                        thinkingBuilder.append(block.getThinking());
                    }
                } else if (AnthropicConsts.CONTENT_TYPE_TOOL_USE.equals(type)) {
                    ToolCallRequest toolCall = new ToolCallRequest();
                    toolCall.setId(resolveToolUseId(block.getId(), index));
                    toolCall.setName(block.getName());
                    toolCall.setArguments(toArgumentsJson(block.getInput()));
                    toolCall.setRawRequest(block);
                    dto.getToolCallRequestList().add(toolCall);
                    index++;
                }
            }
        }
        dto.setText(textBuilder.toString());
        if (thinkingBuilder.length() > 0) {
            dto.setThinking(thinkingBuilder.toString());
        }
        if (!dto.getToolCallRequestList().isEmpty()) {
            dto.setFinishReason(AssistantMessage.FinishReason.TOOL_CALL);
        }
        return dto;
    }

    /**
     * Anthropic 通常会返回 tool_use id，缺失时生成一个稳定的占位 id，保证后续消息关联不出现空值
     */
    protected static String resolveToolUseId(String id, int toolIndex) {
        if (id == null || id.trim().isEmpty()) {
            return TOOL_USE_ID_PREFIX + toolIndex;
        }
        return id;
    }

    protected static List<Map<String, Object>> toAnthropicAssistantBlocks(AssistantMessage msg, int assistantIndex, Deque<String> pendingToolUseIds) {
        List<Map<String, Object>> blocks = new ArrayList<>();

        // 回传历史消息时，需要完整保留带 signature 的 thinking block，否则开启 extended thinking 后会被服务端拒绝
        Object rawMessage = msg.getRawMessage();
        if (rawMessage instanceof AnthropicMessageRespDto) {
            List<AnthropicContentBlock> rawBlocks = ((AnthropicMessageRespDto) rawMessage).getContent();
            if (rawBlocks != null) {
                for (AnthropicContentBlock rawBlock : rawBlocks) {
                    if (rawBlock == null || !AnthropicConsts.CONTENT_TYPE_THINKING.equals(rawBlock.getType())) {
                        continue;
                    }
                    if (rawBlock.getThinking() == null || rawBlock.getThinking().isEmpty()
                            || rawBlock.getSignature() == null || rawBlock.getSignature().isEmpty()) {
                        continue;
                    }
                    blocks.add(thinkingBlock(rawBlock.getThinking(), rawBlock.getSignature()));
                }
            }
        }

        String text = msg.getText();
        if (text != null && !text.isEmpty()) {
            blocks.add(textBlock(text));
        }

        List<ToolCallRequest> toolCallRequestList = msg.getToolCallRequestList();
        if (toolCallRequestList != null) {
            for (ToolCallRequest toolCallRequest : toolCallRequestList) {
                if (toolCallRequest == null) {
                    continue;
                }
                String id = toolCallRequest.getId();
                if (id == null || id.trim().isEmpty()) {
                    id = TOOL_USE_ID_PREFIX + assistantIndex + "_" + UUID.randomUUID().toString().replace("-", "");
                }
                Map<String, Object> input = parseArguments(toolCallRequest.getArguments(), toolCallRequest.getName());
                blocks.add(toolUseBlock(id, toolCallRequest.getName(), input));
                pendingToolUseIds.addLast(id);
            }
        }
        return blocks;
    }

    /**
     * 将同角色的连续消息合并，Anthropic 要求 tool_result 必须位于 user 消息中，且连续同角色消息会带来兼容性问题
     */
    protected static void appendMessage(List<AnthropicMessage> messages, String role, List<Map<String, Object>> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return;
        }
        AnthropicMessage last = messages.isEmpty() ? null : messages.get(messages.size() - 1);
        if (last == null || !role.equals(last.getRole())) {
            messages.add(new AnthropicMessage(role, new ArrayList<>(blocks)));
            return;
        }
        if (last.getContent() == null) {
            last.setContent(new ArrayList<>());
        }
        if (AnthropicConsts.USER.equals(role) && isAllToolResult(blocks)) {
            // tool_result 必须排在 user 消息 content 的最前面
            int insertIndex = 0;
            List<Map<String, Object>> existing = last.getContent();
            while (insertIndex < existing.size()
                    && AnthropicConsts.CONTENT_TYPE_TOOL_RESULT.equals(existing.get(insertIndex).get(BLOCK_FIELD_TYPE))) {
                insertIndex++;
            }
            existing.addAll(insertIndex, blocks);
        } else {
            last.getContent().addAll(blocks);
        }
    }

    protected static boolean isAllToolResult(List<Map<String, Object>> blocks) {
        for (Map<String, Object> block : blocks) {
            if (!AnthropicConsts.CONTENT_TYPE_TOOL_RESULT.equals(block.get(BLOCK_FIELD_TYPE))) {
                return false;
            }
        }
        return true;
    }

    protected static String resolveToolUseId(ToolMessage msg, Deque<String> pendingToolUseIds) {
        String toolUseId = msg.getId();
        if ((toolUseId == null || toolUseId.trim().isEmpty()) && msg.getRequest() != null) {
            toolUseId = msg.getRequest().getId();
        }
        if (toolUseId != null && !toolUseId.trim().isEmpty()) {
            pendingToolUseIds.remove(toolUseId);
            return toolUseId;
        }
        toolUseId = pendingToolUseIds.pollFirst();
        if (toolUseId == null || toolUseId.trim().isEmpty()) {
            throw new IllegalArgumentException("tool message missing tool_use_id for anthropic protocol");
        }
        return toolUseId;
    }

    protected static Map<String, Object> textBlock(String text) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put(BLOCK_FIELD_TYPE, AnthropicConsts.CONTENT_TYPE_TEXT);
        block.put(BLOCK_FIELD_TEXT, text);
        return block;
    }

    protected static Map<String, Object> thinkingBlock(String thinking, String signature) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put(BLOCK_FIELD_TYPE, AnthropicConsts.CONTENT_TYPE_THINKING);
        block.put(BLOCK_FIELD_THINKING, thinking);
        block.put(BLOCK_FIELD_SIGNATURE, signature);
        return block;
    }

    protected static Map<String, Object> toolUseBlock(String id, String name, Map<String, Object> input) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put(BLOCK_FIELD_TYPE, AnthropicConsts.CONTENT_TYPE_TOOL_USE);
        block.put(BLOCK_FIELD_ID, id);
        block.put(BLOCK_FIELD_NAME, name);
        block.put(BLOCK_FIELD_INPUT, input);
        return block;
    }

    protected static Map<String, Object> toolResultBlock(String toolUseId, String content) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put(BLOCK_FIELD_TYPE, AnthropicConsts.CONTENT_TYPE_TOOL_RESULT);
        block.put(BLOCK_FIELD_TOOL_USE_ID, toolUseId);
        block.put(BLOCK_FIELD_CONTENT, content);
        return block;
    }

    /**
     * 将内部工具调用参数（JSON 字符串）转换为 Anthropic tool_use 要求的 input JSON 对象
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
            throw new IllegalArgumentException("invalid json arguments for anthropic tool call [" + toolName + "]: " + arguments, e);
        }
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException("anthropic tool call arguments must be a json object, tool [" + toolName + "], arguments: " + arguments);
        }
        ret.putAll((Map<String, Object>) parsed);
        return ret;
    }

    /**
     * 将 Anthropic 返回的 input JSON 对象转换为内部统一的 JSON 字符串
     */
    protected static String toArgumentsJson(Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return "{}";
        }
        return JSON_SERIALIZER.serialize(input);
    }

    /**
     * 对可能为空的 token 数求和，全部为空时返回 null
     */
    protected static Long sumNullable(Long... values) {
        Long ret = null;
        if (values == null) {
            return null;
        }
        for (Long value : values) {
            if (value == null) {
                continue;
            }
            ret = (ret == null ? 0L : ret) + value;
        }
        return ret;
    }
}
