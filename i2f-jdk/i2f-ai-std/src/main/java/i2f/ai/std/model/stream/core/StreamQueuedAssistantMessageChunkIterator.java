package i2f.ai.std.model.stream.core;

import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;

/**
 * @author Ice2Faith
 * @date 2026/12/15 16:57
 * @desc
 */
public class StreamQueuedAssistantMessageChunkIterator extends StreamQueuedReferenceIterator<AssistantMessageChunk> {

    public AssistantMessage merge() {
        AssistantMessageChunk chunk = StreamChunkMergeHelper.merge(this);
        return StreamChunkMergeHelper.fromChunk(chunk);
    }
}