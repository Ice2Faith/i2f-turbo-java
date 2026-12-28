package i2f.ai.rest.anthropic.model;

import i2f.ai.rest.anthropic.model.data.AnthropicConsts;
import i2f.ai.rest.anthropic.model.data.AnthropicError;
import i2f.ai.rest.anthropic.model.data.AnthropicMessageReqDto;
import i2f.ai.rest.anthropic.model.data.chunk.AnthropicStreamEvent;
import i2f.ai.std.model.stream.core.StreamQueuedReferenceIterator;
import i2f.mutator.BaseMutator;
import i2f.net.http.data.HttpHeaders;
import i2f.net.http.data.HttpRequest;
import i2f.net.http.impl.HttpUrlConnectProcessor;
import i2f.net.http.interfaces.IHttpProcessor;
import i2f.reference.Reference;
import i2f.reflect.ReflectResolver;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * @author Ice2Faith
 * @date 2026/12/15 22:20
 * @desc Anthropic 原生 /v1/messages 流式接口，响应为 SSE（event/data 成对出现），逐事件解析分片
 */
@Data
@NoArgsConstructor
public class AnthropicModelStreamApi implements BaseMutator<AnthropicModelStreamApi> {
    protected static final String SSE_DATA_PREFIX = "data:";
    protected static final String SSE_EVENT_PREFIX = "event:";
    protected static final String SSE_COMMENT_PREFIX = ":";
    protected static final String SSE_DONE = "[DONE]";

    protected IHttpProcessor httpProcessor = new HttpUrlConnectProcessor();
    protected IJsonSerializer jsonSerializer = new Json2Serializer();
    protected String baseUrl;
    protected String apiKey;
    protected String model;
    /**
     * Anthropic API 版本头，默认 2023-06-01
     */
    protected String anthropicVersion = AnthropicAiModel.API_VERSION;
    /**
     * Anthropic Messages API 强制要求 max_tokens 字段
     */
    protected long maxTokens = AnthropicAiModel.DEFAULT_MAX_TOKENS;

    public String getMessagesUrl() {
        return AnthropicAiModel.buildMessagesUrl(baseUrl);
    }

    public void messageSse(AnthropicMessageReqDto req, Consumer<Reference<AnthropicStreamEvent>> eventConsumer) {
        if (req == null) {
            throw new IllegalArgumentException("anthropic message request cannot be null");
        }
        if (req.getModel() == null || req.getModel().trim().isEmpty()) {
            if (model == null || model.trim().isEmpty()) {
                throw new IllegalStateException("anthropic model is empty, please set model such as: claude-sonnet-4-5");
            }
            req.setModel(model);
        }
        if (req.getMax_tokens() == null || req.getMax_tokens() <= 0) {
            if (maxTokens <= 0) {
                throw new IllegalStateException("anthropic maxTokens must be greater than 0");
            }
            req.setMax_tokens(maxTokens);
        }
        if (req.getMessages() == null || req.getMessages().isEmpty()) {
            throw new IllegalArgumentException("anthropic messages cannot be empty");
        }
        try {
            // 强制开启流式输出，Anthropic 会以 SSE 事件流返回增量分片
            req.setStream(Boolean.TRUE);

            Map<String, Object> reqMap = new HashMap<>();
            ReflectResolver.bean2map(req, reqMap);
            AnthropicAiModel.removeHollowFields(reqMap);

            String version = anthropicVersion;
            if (version == null || version.trim().isEmpty()) {
                version = AnthropicAiModel.API_VERSION;
            }
            String finalVersion = version;
            httpProcessor.http(HttpRequest.doPost(getMessagesUrl())
                            .set(u -> u::json)
                            .set(u -> u::applyHeader, (HttpHeaders headers) -> {
                                headers.add(AnthropicAiModel.HEADER_ANTHROPIC_VERSION, finalVersion);
                                if (apiKey != null && !apiKey.isEmpty()) {
                                    headers.add(AnthropicAiModel.HEADER_API_KEY, apiKey);
                                }
                            })
                            .set(u -> u::setData, reqMap)
                            .done(),
                    response -> {
                        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.getInputStream(), StandardCharsets.UTF_8))) {
                            String line = null;
                            while ((line = reader.readLine()) != null) {
                                line = line.trim();
                                if (line.isEmpty() || line.startsWith(SSE_COMMENT_PREFIX) || line.startsWith(SSE_EVENT_PREFIX)) {
                                    continue;
                                }
                                if (!line.startsWith(SSE_DATA_PREFIX)) {
                                    continue;
                                }
                                String data = line.substring(SSE_DATA_PREFIX.length()).trim();
                                if (data.isEmpty() || SSE_DONE.equals(data)) {
                                    continue;
                                }
                                AnthropicStreamEvent event = (AnthropicStreamEvent) jsonSerializer.deserialize(data, AnthropicStreamEvent.class);
                                if (event == null || event.getType() == null) {
                                    continue;
                                }
                                String type = event.getType();
                                // ping 为心跳事件，不参与业务处理
                                if (AnthropicConsts.STREAM_EVENT_PING.equals(type)) {
                                    continue;
                                }
                                if (AnthropicConsts.STREAM_EVENT_ERROR.equals(type)) {
                                    throw new IllegalStateException("anthropic request failed: " + formatError(event.getError()));
                                }
                                eventConsumer.accept(Reference.of(event));
                                if (AnthropicConsts.STREAM_EVENT_MESSAGE_STOP.equals(type)) {
                                    eventConsumer.accept(Reference.finish());
                                    return null;
                                }
                            }
                        }
                        eventConsumer.accept(Reference.finish());
                        return null;
                    });
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    protected static String formatError(AnthropicError error) {
        if (error == null) {
            return "unknown error";
        }
        return error.getType() + ": " + error.getMessage();
    }

    public AnthropicStreamEventIterator messageStreamIterator(AnthropicMessageReqDto req) {
        return messageStreamIterator(req, null);
    }

    public AnthropicStreamEventIterator messageStreamIterator(AnthropicMessageReqDto req, ExecutorService pool) {
        AnthropicStreamEventIterator ret = new AnthropicStreamEventIterator();
        Runnable task = () -> {
            try {
                messageSse(req, ret::enqueue);
            } catch (Throwable e) {
                ret.error(e);
            } finally {
                ret.finish();
            }
        };
        if (pool != null) {
            pool.submit(task);
        } else {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            thread.start();
        }
        return ret;
    }

    public static class AnthropicStreamEventIterator extends StreamQueuedReferenceIterator<AnthropicStreamEvent> {

    }
}
