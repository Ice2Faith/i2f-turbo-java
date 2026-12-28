package i2f.ai.rest.ollama.model;

import i2f.ai.rest.ollama.model.data.OllamaAssistantMessageRespDto;
import i2f.ai.rest.ollama.model.data.OllamaChatReqDto;
import i2f.ai.rest.ollama.model.data.OllamaChatRespDto;
import i2f.ai.rest.ollama.model.data.OllamaToolCall;
import i2f.ai.std.model.stream.core.StreamQueuedReferenceIterator;
import i2f.mutator.BaseMutator;
import i2f.net.http.consts.HttpHeaderConstants;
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
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * @author Ice2Faith
 * @date 2026/12/15 21:30
 * @desc Ollama 原生 /api/chat 流式接口，响应为换行分隔的 JSON（NDJSON），逐行解析分片
 */
@Data
@NoArgsConstructor
public class HttpOllamaModelStreamApi implements BaseMutator<HttpOllamaModelStreamApi> {
    protected IHttpProcessor httpProcessor = new HttpUrlConnectProcessor();
    protected IJsonSerializer jsonSerializer = new Json2Serializer();
    protected String baseUrl;
    /**
     * 可选的访问令牌，Ollama 本地部署通常不需要，云端或网关场景通过 Bearer 认证
     */
    protected String apiKey;
    protected String model;

    public String getChatUrl() {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            throw new IllegalStateException("ollama baseUrl is empty, please set baseUrl such as: http://localhost:11434");
        }
        String ret = baseUrl.trim();
        while (ret.endsWith("/")) {
            ret = ret.substring(0, ret.length() - 1);
        }
        return ret + HttpOllamaAiModel.CHAT_PATH;
    }

    public OllamaChatRespDto chat(OllamaChatReqDto req) {
        OllamaChatRespDto ret = new OllamaChatRespDto();
        chatStream(req, ref -> {
            mergeChunk(ret, ref);
        });
        return ret;
    }

    public static OllamaChatRespDto mergeStream(Iterator<OllamaChatRespDto> iterator) {
        OllamaChatRespDto ret = new OllamaChatRespDto();
        while (iterator.hasNext()) {
            OllamaChatRespDto chunk = iterator.next();
            mergeChunk(ret, chunk);
        }
        return ret;
    }

    public static void mergeChunk(OllamaChatRespDto ret, Reference<OllamaChatRespDto> ref) {
        if (!ref.isValue()) {
            return;
        }
        mergeChunk(ret, ref.get());
    }

    public static void mergeChunk(OllamaChatRespDto ret, OllamaChatRespDto chunk) {
        if (ret == null || chunk == null) {
            return;
        }
        // 说明：Ollama 的每个分片都会重复携带 model/created_at 等元信息，这里取最后一个非空值覆盖，不能字符串拼接
        ret.setModel(nvl(chunk.getModel(), ret.getModel()));
        ret.setCreated_at(nvl(chunk.getCreated_at(), ret.getCreated_at()));
        ret.setDone(Boolean.TRUE.equals(ret.getDone()) || Boolean.TRUE.equals(chunk.getDone()));
        ret.setDone_reason(merge(ret.getDone_reason(), chunk.getDone_reason()));
        ret.setError(merge(ret.getError(), chunk.getError()));
        ret.setTotal_duration(nvl(chunk.getTotal_duration(), ret.getTotal_duration()));
        ret.setLoad_duration(nvl(chunk.getLoad_duration(), ret.getLoad_duration()));
        // 注意：prompt_eval_count/eval_count 等用量计数只在最后一个分片出现，使用累加合并
        ret.setPrompt_eval_count(sum(ret.getPrompt_eval_count(), chunk.getPrompt_eval_count()));
        ret.setPrompt_eval_duration(sum(ret.getPrompt_eval_duration(), chunk.getPrompt_eval_duration()));
        ret.setEval_count(sum(ret.getEval_count(), chunk.getEval_count()));
        ret.setEval_duration(sum(ret.getEval_duration(), chunk.getEval_duration()));

        OllamaAssistantMessageRespDto chunkMessage = chunk.getMessage();
        if (chunkMessage == null) {
            return;
        }
        if (ret.getMessage() == null) {
            ret.setMessage(new OllamaAssistantMessageRespDto());
        }
        OllamaAssistantMessageRespDto message = ret.getMessage();
        message.setContent(merge(message.getContent(), chunkMessage.getContent()));
        message.setThinking(merge(message.getThinking(), chunkMessage.getThinking()));

        List<OllamaToolCall> chunkCalls = chunkMessage.getTool_calls();
        if (chunkCalls == null || chunkCalls.isEmpty()) {
            return;
        }
        if (message.getTool_calls() == null) {
            message.setTool_calls(new ArrayList<>());
        }
        // Ollama 原生协议的工具调用在单个分片中以完整对象下发，直接追加即可
        message.getTool_calls().addAll(chunkCalls);
    }

    public static String merge(String s1, String s2) {
        if (s1 == null && s2 == null) {
            return null;
        }
        return nvl(s1, "") + nvl(s2, "");
    }

    public static Long sum(Long left, Long right) {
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

    public static <T> T nvl(T value, T def) {
        return value == null ? def : value;
    }

    public void chatStream(OllamaChatReqDto req, Consumer<Reference<OllamaChatRespDto>> chunkConsumer) {
        if (req == null) {
            throw new IllegalArgumentException("ollama chat request cannot be null");
        }
        if (req.getModel() == null || req.getModel().trim().isEmpty()) {
            if (model == null || model.trim().isEmpty()) {
                throw new IllegalStateException("ollama model is empty, please set model such as: qwen3");
            }
            req.setModel(model);
        }
        try {
            // 强制开启流式输出，Ollama 会按 NDJSON 逐行返回增量分片
            req.setStream(Boolean.TRUE);

            Map<String, Object> reqMap = new HashMap<>();
            ReflectResolver.bean2map(req, reqMap);
            HttpOllamaAiModel.removeHollowFields(reqMap);

            httpProcessor.http(HttpRequest.doPost(getChatUrl())
                            .set(u -> u::json)
                            .set(u -> u::applyHeader, (HttpHeaders headers) -> {
                                if (apiKey != null && !apiKey.isEmpty()) {
                                    headers.add(HttpHeaderConstants.Authorization, HttpHeaderConstants.Bearer + " " + apiKey);
                                }
                            })
                            .set(u -> u::setData, reqMap)
                            .done(),
                    response -> {
                        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.getInputStream(), StandardCharsets.UTF_8))) {
                            String line = null;
                            while ((line = reader.readLine()) != null) {
                                line = line.trim();
                                // Ollama 以空行分隔/结束 NDJSON 响应，空行直接忽略
                                if (line.isEmpty()) {
                                    continue;
                                }
                                OllamaChatRespDto resp = (OllamaChatRespDto) jsonSerializer.deserialize(line, OllamaChatRespDto.class);
                                if (resp == null) {
                                    continue;
                                }
                                if (resp.getError() != null && !resp.getError().trim().isEmpty()) {
                                    throw new IllegalStateException("ollama chat failed: " + resp.getError());
                                }
                                chunkConsumer.accept(Reference.of(resp));
                                if (Boolean.TRUE.equals(resp.getDone())) {
                                    // 最后一个分片可能携带最终内容与用量，先下发分片再结束流
                                    chunkConsumer.accept(Reference.finish());
                                    return null;
                                }
                            }
                        }
                        chunkConsumer.accept(Reference.finish());
                        return null;
                    });
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    public OllamaChatChunkIterator chatStreamIterator(OllamaChatReqDto req) {
        return chatStreamIterator(req, null);
    }

    public OllamaChatChunkIterator chatStreamIterator(OllamaChatReqDto req, ExecutorService pool) {
        OllamaChatChunkIterator ret = new OllamaChatChunkIterator();
        Runnable task = () -> {
            try {
                chatStream(req, ret::enqueue);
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

    public static class OllamaChatChunkIterator extends StreamQueuedReferenceIterator<OllamaChatRespDto> {

        public OllamaChatRespDto merge() {
            return mergeStream(this);
        }
    }
}
