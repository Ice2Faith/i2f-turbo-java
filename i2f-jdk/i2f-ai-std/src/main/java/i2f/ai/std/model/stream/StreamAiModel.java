package i2f.ai.std.model.stream;

import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.stream.core.StreamChunkMergeHelper;
import i2f.ai.std.model.stream.core.StreamQueuedAssistantMessageChunkIterator;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.reference.Reference;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * @author Ice2Faith
 * @date 2026/12/15 16:21
 * @desc
 */
public interface StreamAiModel extends AiModel {

    void stream(AiRequest request, Consumer<Reference<AssistantMessageChunk>> consumer);

    default Iterator<AssistantMessageChunk> stream(AiRequest request) {
        return stream(request, (ExecutorService) null);
    }

    default Iterator<AssistantMessageChunk> stream(AiRequest request, ExecutorService pool) {
        StreamQueuedAssistantMessageChunkIterator iterator = new StreamQueuedAssistantMessageChunkIterator();
        Runnable task = () -> {
            try {
                stream(request, ref -> {
                    iterator.enqueue(ref);
                });
            } catch (Throwable e) {
                iterator.error(e);
            } finally {
                iterator.finish();
            }
        };
        if (pool != null) {
            pool.submit(task);
        } else {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            thread.start();
        }
        return iterator;
    }

    @Override
    default AssistantMessage generate(AiRequest req) {
        List<AssistantMessageChunk> chunks = new ArrayList<>();
        stream(req, ref -> {
            if (ref.isFinish()) {
                return;
            }
            chunks.add(ref.get());
        });
        return StreamChunkMergeHelper.fromChunk(StreamChunkMergeHelper.merge(chunks));
    }
}
