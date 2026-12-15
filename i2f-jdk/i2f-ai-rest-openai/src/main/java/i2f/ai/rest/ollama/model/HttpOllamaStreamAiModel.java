package i2f.ai.rest.ollama.model;

import i2f.ai.rest.ollama.model.data.OllamaChatReqDto;
import i2f.ai.rest.ollama.model.data.OllamaChatRespDto;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.stream.StreamAiModel;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.reference.Reference;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.function.Consumer;

/**
 * @author Ice2Faith
 * @date 2026/12/15 21:40
 * @desc Ollama 原生 /api/chat 协议的流式打字机模型，逐分片下发增量内容
 */
@Data
@NoArgsConstructor
public class HttpOllamaStreamAiModel implements StreamAiModel {
    protected HttpOllamaModelStreamApi streamApi;

    public HttpOllamaStreamAiModel(HttpOllamaModelStreamApi streamApi) {
        this.streamApi = streamApi;
    }

    @Override
    public void stream(AiRequest req, Consumer<Reference<AssistantMessageChunk>> consumer) {
        if (req == null) {
            throw new IllegalArgumentException("ai request cannot be null");
        }
        if (streamApi == null) {
            throw new IllegalStateException("ollama stream api is null, please set streamApi");
        }

        OllamaChatReqDto reqDto = HttpOllamaAiModel.buildChatReq(req, streamApi.getModel(), true);

        streamApi.chatStream(reqDto, ref -> {
            if (ref.isFinish()) {
                consumer.accept(Reference.finish());
                return;
            }
            OllamaChatRespDto dto = ref.get();
            if (dto == null) {
                return;
            }
            AssistantMessageChunk chunk = OllamaMessageHelper.fromOllamaChatChunk(dto);
            consumer.accept(Reference.of(chunk));
        });
    }
}
