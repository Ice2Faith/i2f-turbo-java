package i2f.ai.rest.anthropic.model;

import i2f.ai.rest.anthropic.model.data.AnthropicMessageReqDto;
import i2f.ai.rest.anthropic.model.data.chunk.AnthropicStreamEvent;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.stream.StreamAiModel;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.reference.Reference;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.function.Consumer;

/**
 * @author Ice2Faith
 * @date 2026/12/15 22:25
 * @desc Anthropic 原生 /v1/messages 协议的流式打字机模型，逐分片下发增量内容
 */
@Data
@NoArgsConstructor
public class AnthropicStreamAiModel implements StreamAiModel {
    protected AnthropicModelStreamApi streamApi;

    public AnthropicStreamAiModel(AnthropicModelStreamApi streamApi) {
        this.streamApi = streamApi;
    }

    @Override
    public void stream(AiRequest req, Consumer<Reference<AssistantMessageChunk>> consumer) {
        if (req == null) {
            throw new IllegalArgumentException("ai request cannot be null");
        }
        if (streamApi == null) {
            throw new IllegalStateException("anthropic stream api is null, please set streamApi");
        }

        AnthropicMessageReqDto reqDto = AnthropicAiModel.buildMessageReq(req, streamApi.getModel(), streamApi.getMaxTokens(), true);
        AnthropicStreamChunkConverter converter = new AnthropicStreamChunkConverter();

        streamApi.messageSse(reqDto, ref -> {
            if (ref.isFinish()) {
                consumer.accept(Reference.finish());
                return;
            }
            AnthropicStreamEvent event = ref.get();
            if (event == null) {
                return;
            }
            AssistantMessageChunk chunk = converter.toChunk(event);
            if (chunk == null) {
                return;
            }
            consumer.accept(Reference.of(chunk));
        });
    }
}
