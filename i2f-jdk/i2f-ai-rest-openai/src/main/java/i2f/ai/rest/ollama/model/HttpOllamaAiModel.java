package i2f.ai.rest.ollama.model;

import i2f.ai.rest.ollama.model.data.OllamaAssistantMessageRespDto;
import i2f.ai.rest.ollama.model.data.OllamaChatReqDto;
import i2f.ai.rest.ollama.model.data.OllamaChatRespDto;
import i2f.ai.rest.ollama.model.data.OllamaToolsDefinition;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.schema.data.FunctionJsonSchema;
import i2f.mutator.BaseMutator;
import i2f.net.http.consts.HttpMethodConstants;
import i2f.net.http.data.HttpHeaders;
import i2f.net.http.rest.IRestClient;
import i2f.net.http.rest.data.RestHttpRequest;
import i2f.net.http.rest.data.RestHttpResponse;
import i2f.net.http.rest.impl.HttpProcessorRestClient;
import i2f.reflect.ReflectResolver;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.util.*;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:19
 * @desc Ollama 原生 /api/chat 端点对接（非 OpenAI 兼容端点）
 */
@Data
@NoArgsConstructor
public class HttpOllamaAiModel implements AiModel, BaseMutator<HttpOllamaAiModel> {
    /**
     * Ollama 原生协议路径前缀
     */
    public static final String CHAT_PATH = "/api/chat";

    protected IRestClient restClient = new HttpProcessorRestClient();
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
        return ret + CHAT_PATH;
    }

    /**
     * 根据标准请求构造 Ollama 原生 /api/chat 请求体，供非流式与流式实现共用
     */
    public static OllamaChatReqDto buildChatReq(AiRequest req, String model, boolean stream) {
        if (req == null) {
            throw new IllegalArgumentException("ai request cannot be null");
        }
        if (model == null || model.trim().isEmpty()) {
            throw new IllegalStateException("ollama model is empty, please set model such as: qwen3");
        }

        OllamaChatReqDto reqDto = new OllamaChatReqDto();
        // 注意：Ollama 的 /api/chat 默认 stream=true，非流式场景必须显式关闭
        reqDto.setStream(stream ? Boolean.TRUE : Boolean.FALSE);
        reqDto.setModel(model);
        reqDto.setMessages(new ArrayList<>());

        List<ToolDefinition> toolList = req.getToolList();
        if (toolList != null) {
            List<OllamaToolsDefinition> tools = new ArrayList<>();
            for (ToolDefinition tool : toolList) {
                if (tool == null) {
                    continue;
                }
                FunctionJsonSchema jsonSchema = tool.getJsonSchema();
                if (jsonSchema == null) {
                    continue;
                }
                tools.add(new OllamaToolsDefinition(jsonSchema));
            }
            if (!tools.isEmpty()) {
                reqDto.setTools(tools);
            }
        }

        reqDto.getMessages().addAll(OllamaMessageHelper.toOllamaMessages(req.getMessageList()));
        return reqDto;
    }

    @Override
    public AssistantMessage generate(AiRequest req) {
        // 注意：Ollama 的 /api/chat 默认 stream=true，这里只需要非流式结果，必须显式关闭
        OllamaChatReqDto reqDto = buildChatReq(req, model, false);

        OllamaChatRespDto resp = chat(reqDto);
        if (resp == null) {
            throw new IllegalStateException("ollama chat response is empty");
        }
        OllamaAssistantMessageRespDto message = resp.getMessage();
        if (message == null) {
            String error = resp.getError();
            if (error == null || error.trim().isEmpty()) {
                throw new IllegalStateException("ollama chat response has no message");
            }
            throw new IllegalStateException("ollama chat failed: " + error);
        }
        return OllamaMessageHelper.fromOllamaAssistantMessage(message, resp);
    }

    public OllamaChatRespDto chat(OllamaChatReqDto req) {
        if (req == null) {
            throw new IllegalArgumentException("ollama chat request cannot be null");
        }
        try {
            // 强制关闭流式输出，避免 Ollama 返回多行 NDJSON 导致反序列化失败
            req.setStream(Boolean.FALSE);

            Map<String, Object> reqMap = new HashMap<>();
            ReflectResolver.bean2map(req, reqMap);
            removeHollowFields(reqMap);

            RestHttpResponse<OllamaChatRespDto> resp = restClient.rest(new RestHttpRequest().toMutator()
                            .set(u -> u::setUrl, getChatUrl())
                            .set(u -> u::setMethod, HttpMethodConstants.POST)
                            .set(u -> u::setHeaders, HttpHeaders.create()
                                    .apply(headers -> {
                                        if (apiKey != null && !apiKey.isEmpty()) {
                                            headers.add("Authorization", "Bearer " + apiKey);
                                        }
                                    })
                            )
                            .set(u -> u::setBody, reqMap)
                            .done(),
                    OllamaChatRespDto.class);
            return resp.getBody();
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    /**
     * 移除请求中的空字段，避免向 Ollama 提交无意义的 null/空集合/空Map
     */
    protected static void removeHollowFields(Map<String, Object> reqMap) {
        Set<String> removeKeys = new HashSet<>();
        for (Map.Entry<String, Object> entry : reqMap.entrySet()) {
            Object value = entry.getValue();
            if (value == null) {
                removeKeys.add(entry.getKey());
            } else if (value instanceof Collection) {
                Collection<?> col = (Collection<?>) value;
                if (col.isEmpty()) {
                    removeKeys.add(entry.getKey());
                }
            } else if (value instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) value;
                if (map.isEmpty()) {
                    removeKeys.add(entry.getKey());
                }
            }
            // 注意：Boolean.FALSE 属于有效业务值，不能作为空值移除
        }
        for (String key : removeKeys) {
            reqMap.remove(key);
        }
    }
}
