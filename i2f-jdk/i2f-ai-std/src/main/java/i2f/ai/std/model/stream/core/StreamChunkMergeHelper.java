package i2f.ai.std.model.stream.core;

import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.ai.std.model.stream.data.ToolCallRequestChunk;
import i2f.reference.Reference;

import java.util.*;

/**
 * @author Ice2Faith
 * @date 2026/12/15 16:26
 * @desc
 */
public class StreamChunkMergeHelper {
    public static AssistantMessage fromChunk(AssistantMessageChunk chunk) {
        AssistantMessage ret = new AssistantMessage();
        ret.setText(chunk.getText());
        ret.setThinking(chunk.getThinking());
        ret.setFinishReason(AssistantMessage.FinishReason.STOP);
        ret.setToolCallRequestList(null);
        ret.setUsage(new AiUsage());

        if (chunk.getUsage() != null) {
            ret.getUsage().setInputTokens(chunk.getUsage().getInputTokens());
            ret.getUsage().setOutputTokens(chunk.getUsage().getOutputTokens());
            ret.getUsage().setTotalTokens(chunk.getUsage().getTotalTokens());
        }

        List<ToolCallRequestChunk> callList = chunk.getToolCallRequestList();
        if (callList != null && !callList.isEmpty()) {
            for (ToolCallRequestChunk item : callList) {
                ToolCallRequest call = new ToolCallRequest();
                call.setId(item.getId());
                call.setName(item.getName());
                call.setArguments(item.getArguments());

                if (ret.getToolCallRequestList() == null) {
                    ret.setToolCallRequestList(new ArrayList<>());
                }
                ret.getToolCallRequestList().add(call);

                ret.setFinishReason(AssistantMessage.FinishReason.TOOL_CALL);
            }
        }
        return ret;
    }

    public static AssistantMessageChunk mergeRefs(Iterator<Reference<AssistantMessageChunk>> iterator) {
        AssistantMessageChunk ret = new AssistantMessageChunk();
        while (iterator.hasNext()) {
            Reference<AssistantMessageChunk> ref = iterator.next();
            if (!ref.isValue()) {
                continue;
            }
            AssistantMessageChunk next = ref.get();
            merge(ret, next);
        }
        return ret;
    }

    public static AssistantMessageChunk merge(Iterable<AssistantMessageChunk> iterable) {
        return merge(iterable.iterator());
    }

    public static AssistantMessageChunk merge(Iterator<AssistantMessageChunk> iterator) {
        AssistantMessageChunk ret = new AssistantMessageChunk();
        while (iterator.hasNext()) {
            AssistantMessageChunk next = iterator.next();
            merge(ret, next);
        }
        return ret;
    }

    public static AssistantMessageChunk merge(AssistantMessageChunk ret, AssistantMessageChunk next) {
        String finishReason = ret.getFinishReason();
        Map<Integer, ToolCallRequestChunk> callMap = new TreeMap<>();
        List<ToolCallRequestChunk> retList = ret.getToolCallRequestList();
        if (retList != null) {
            for (ToolCallRequestChunk item : retList) {
                callMap.put(item.getIndex(), item);
            }
        }
        ret.setToolCallRequestList(null);
        if (ret.getUsage() == null) {
            ret.setUsage(new AiUsage());
        }

        if (next != null) {
            ret.setText(merge(ret.getText(), next.getText()));
            ret.setThinking(merge(ret.getThinking(), next.getThinking()));
            finishReason = merge(finishReason, next.getFinishReason());

            if (next.getUsage() != null) {
                ret.getUsage().setInputTokens(merge(ret.getUsage().getInputTokens(), next.getUsage().getInputTokens()));
                ret.getUsage().setOutputTokens(merge(ret.getUsage().getOutputTokens(), next.getUsage().getOutputTokens()));
                ret.getUsage().setTotalTokens(merge(ret.getUsage().getTotalTokens(), next.getUsage().getTotalTokens()));

            }
            List<ToolCallRequestChunk> callList = next.getToolCallRequestList();
            if (callList != null) {
                for (ToolCallRequestChunk chunk : callList) {
                    int index = chunk.getIndex();
                    ToolCallRequestChunk call = callMap.computeIfAbsent(index, k -> new ToolCallRequestChunk());

                    call.setIndex(index);
                    call.setId(merge(call.getId(), chunk.getId()));
                    call.setName(merge(call.getName(), chunk.getName()));
                    call.setArguments(merge(call.getArguments(), chunk.getArguments()));
                }
            }

        }
        ret.setFinishReason(finishReason);

        for (Map.Entry<Integer, ToolCallRequestChunk> entry : callMap.entrySet()) {
            if (ret.getToolCallRequestList() == null) {
                ret.setToolCallRequestList(new ArrayList<>());
            }
            ret.getToolCallRequestList().add(entry.getValue());
        }
        return ret;
    }

    public static <T> T nvl(T val, T def) {
        return val == null ? def : val;
    }

    public static Long merge(Long left, Long right) {
        if (left == null && right == null) {
            return null;
        }
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left + right;
    }

    public static String merge(String left, String right) {
        if (left == null && right == null) {
            return null;
        }
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left + right;
    }
}
