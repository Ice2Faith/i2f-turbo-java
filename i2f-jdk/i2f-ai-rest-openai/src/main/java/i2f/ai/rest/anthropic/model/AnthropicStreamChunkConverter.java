package i2f.ai.rest.anthropic.model;

import i2f.ai.rest.anthropic.model.data.AnthropicConsts;
import i2f.ai.rest.anthropic.model.data.AnthropicContentBlock;
import i2f.ai.rest.anthropic.model.data.AnthropicMessageRespDto;
import i2f.ai.rest.anthropic.model.data.AnthropicUsage;
import i2f.ai.rest.anthropic.model.data.chunk.AnthropicStreamDelta;
import i2f.ai.rest.anthropic.model.data.chunk.AnthropicStreamEvent;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.ai.std.model.stream.data.ToolCallRequestChunk;

import java.util.*;

/**
 * @author Ice2Faith
 * @date 2026/12/15 22:15
 * @desc 将 Anthropic 流式 SSE 事件按序转换为统一的 AssistantMessageChunk 打字机分片
 * 注意：一次流式请求必须使用独立的实例，内部维护内容块序号到工具调用序号的映射以及用量统计
 */
public class AnthropicStreamChunkConverter {
    /**
     * 来自 message_start 的输入 token（已合并缓存读写部分），与 AnthropicMessageHelper 口径保持一致
     */
    protected Long inputTokens;
    /**
     * content block 序号 -> 工具调用序号（tool index 从 0 开始，供增量参数分片关联）
     */
    protected final Map<Integer, Integer> blockToolIndexMap = new HashMap<>();
    /**
     * 已收到参数增量的 content block 序号，用于在 content_block_stop 时为无参工具调用兜底 "{}"
     */
    protected final Set<Integer> toolArgumentsSeenBlocks = new HashSet<>();

    public AssistantMessageChunk toChunk(AnthropicStreamEvent event) {
        if (event == null || event.getType() == null) {
            return null;
        }
        String type = event.getType();
        if (AnthropicConsts.STREAM_EVENT_MESSAGE_START.equals(type)) {
            handleMessageStart(event);
            return null;
        }
        if (AnthropicConsts.STREAM_EVENT_CONTENT_BLOCK_START.equals(type)) {
            return handleContentBlockStart(event);
        }
        if (AnthropicConsts.STREAM_EVENT_CONTENT_BLOCK_DELTA.equals(type)) {
            return handleContentBlockDelta(event);
        }
        if (AnthropicConsts.STREAM_EVENT_CONTENT_BLOCK_STOP.equals(type)) {
            return handleContentBlockStop(event);
        }
        if (AnthropicConsts.STREAM_EVENT_MESSAGE_DELTA.equals(type)) {
            return handleMessageDelta(event);
        }
        // content_block_stop / message_stop / ping 等事件不产生文本分片
        return null;
    }

    protected void handleMessageStart(AnthropicStreamEvent event) {
        AnthropicMessageRespDto message = event.getMessage();
        if (message == null) {
            return;
        }
        AnthropicUsage usage = message.getUsage();
        if (usage == null) {
            return;
        }
        // Anthropic 的 input_tokens 不含缓存部分，这里将缓存读写 token 一并计入输入 token
        inputTokens = AnthropicMessageHelper.sumNullable(usage.getInput_tokens(),
                usage.getCache_creation_input_tokens(), usage.getCache_read_input_tokens());
    }

    protected AssistantMessageChunk handleContentBlockStart(AnthropicStreamEvent event) {
        AnthropicContentBlock block = event.getContent_block();
        if (block == null || block.getType() == null) {
            return null;
        }
        String blockType = block.getType();
        if (AnthropicConsts.CONTENT_TYPE_TEXT.equals(blockType)) {
            if (block.getText() == null || block.getText().isEmpty()) {
                return null;
            }
            AssistantMessageChunk chunk = new AssistantMessageChunk();
            chunk.setText(block.getText());
            return chunk;
        }
        if (AnthropicConsts.CONTENT_TYPE_THINKING.equals(blockType)) {
            if (block.getThinking() == null || block.getThinking().isEmpty()) {
                return null;
            }
            AssistantMessageChunk chunk = new AssistantMessageChunk();
            chunk.setThinking(block.getThinking());
            return chunk;
        }
        if (AnthropicConsts.CONTENT_TYPE_TOOL_USE.equals(blockType)) {
            int toolIndex = resolveToolIndex(event.getIndex());
            ToolCallRequestChunk toolCall = new ToolCallRequestChunk();
            toolCall.setIndex(toolIndex);
            toolCall.setId(AnthropicMessageHelper.resolveToolUseId(block.getId(), toolIndex));
            toolCall.setName(block.getName());
            // 注意：arguments 不在起始块设置，由后续 input_json_delta 的 partial_json 片段增量拼接

            AssistantMessageChunk chunk = new AssistantMessageChunk();
            chunk.setToolCallRequestList(new ArrayList<>());
            chunk.getToolCallRequestList().add(toolCall);
            return chunk;
        }
        return null;
    }

    protected AssistantMessageChunk handleContentBlockDelta(AnthropicStreamEvent event) {
        AnthropicStreamDelta delta = event.getDelta();
        if (delta == null || delta.getType() == null) {
            return null;
        }
        String deltaType = delta.getType();
        if (AnthropicConsts.DELTA_TYPE_TEXT.equals(deltaType)) {
            if (delta.getText() == null || delta.getText().isEmpty()) {
                return null;
            }
            AssistantMessageChunk chunk = new AssistantMessageChunk();
            chunk.setText(delta.getText());
            return chunk;
        }
        if (AnthropicConsts.DELTA_TYPE_THINKING.equals(deltaType)) {
            if (delta.getThinking() == null || delta.getThinking().isEmpty()) {
                return null;
            }
            AssistantMessageChunk chunk = new AssistantMessageChunk();
            chunk.setThinking(delta.getThinking());
            return chunk;
        }
        if (AnthropicConsts.DELTA_TYPE_SIGNATURE.equals(deltaType)) {
            // 思考签名仅用于回传历史消息时的完整性校验，不属于打字机展示内容
            return null;
        }
        if (AnthropicConsts.DELTA_TYPE_INPUT_JSON.equals(deltaType)) {
            if (delta.getPartial_json() == null || delta.getPartial_json().isEmpty()) {
                return null;
            }
            Integer blockIndex = event.getIndex();
            if (blockIndex != null) {
                toolArgumentsSeenBlocks.add(blockIndex);
            }
            int toolIndex = resolveToolIndex(blockIndex);
            ToolCallRequestChunk toolCall = new ToolCallRequestChunk();
            toolCall.setIndex(toolIndex);
            toolCall.setArguments(delta.getPartial_json());

            AssistantMessageChunk chunk = new AssistantMessageChunk();
            chunk.setToolCallRequestList(new ArrayList<>());
            chunk.getToolCallRequestList().add(toolCall);
            return chunk;
        }
        return null;
    }

    protected AssistantMessageChunk handleContentBlockStop(AnthropicStreamEvent event) {
        Integer blockIndex = event.getIndex();
        if (blockIndex == null) {
            return null;
        }
        Integer toolIndex = blockToolIndexMap.get(blockIndex);
        if (toolIndex == null) {
            return null;
        }
        if (toolArgumentsSeenBlocks.contains(blockIndex)) {
            return null;
        }
        // 无参工具调用不会返回 input_json_delta，这里兜底下发 "{}"，与非流式转换保持一致
        toolArgumentsSeenBlocks.add(blockIndex);
        ToolCallRequestChunk toolCall = new ToolCallRequestChunk();
        toolCall.setIndex(toolIndex);
        toolCall.setArguments("{}");

        AssistantMessageChunk chunk = new AssistantMessageChunk();
        chunk.setToolCallRequestList(new ArrayList<>());
        chunk.getToolCallRequestList().add(toolCall);
        return chunk;
    }

    protected AssistantMessageChunk handleMessageDelta(AnthropicStreamEvent event) {
        AssistantMessageChunk chunk = new AssistantMessageChunk();
        chunk.setUsage(new AiUsage());

        AnthropicStreamDelta delta = event.getDelta();
        if (delta != null && delta.getStop_reason() != null && !delta.getStop_reason().trim().isEmpty()) {
            chunk.setFinishReason(delta.getStop_reason());
        }

        AnthropicUsage usage = event.getUsage();
        if (usage != null) {
            // 注意：message_delta 的 output_tokens 是累计终值，前面分片未统计过输出 token，这里不会重复累加
            if (inputTokens == null) {
                inputTokens = AnthropicMessageHelper.sumNullable(usage.getInput_tokens(),
                        usage.getCache_creation_input_tokens(), usage.getCache_read_input_tokens());
            }
            Long outputTokens = usage.getOutput_tokens();
            chunk.getUsage().setInputTokens(inputTokens);
            chunk.getUsage().setOutputTokens(outputTokens);
            if (inputTokens != null && outputTokens != null) {
                chunk.getUsage().setTotalTokens(inputTokens + outputTokens);
            }
        }

        if (chunk.getFinishReason() == null
                && chunk.getUsage().getInputTokens() == null
                && chunk.getUsage().getOutputTokens() == null) {
            return null;
        }
        return chunk;
    }

    protected int resolveToolIndex(Integer blockIndex) {
        if (blockIndex == null) {
            return blockToolIndexMap.size();
        }
        Integer toolIndex = blockToolIndexMap.get(blockIndex);
        if (toolIndex == null) {
            toolIndex = blockToolIndexMap.size();
            blockToolIndexMap.put(blockIndex, toolIndex);
        }
        return toolIndex;
    }
}
