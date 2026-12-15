package i2f.ai.rest.anthropic.model;

import i2f.ai.rest.anthropic.model.data.*;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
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
 * @date 2026/12/14 23:30
 * @desc Anthropic 原生 /v1/messages 端点对接（Claude Messages API）
 */
@Data
@NoArgsConstructor
public class AnthropicAiModel implements AiModel, BaseMutator<AnthropicAiModel> {
    public static final String MESSAGES_PATH = "/v1/messages";
    public static final String API_VERSION = "2023-06-01";
    public static final String HEADER_API_KEY = "x-api-key";
    public static final String HEADER_ANTHROPIC_VERSION = "anthropic-version";
    public static final long DEFAULT_MAX_TOKENS = 4096L;
    protected static final String V1_SUFFIX = "/v1";

    protected IRestClient restClient = new HttpProcessorRestClient();
    protected String baseUrl;
    protected String apiKey;
    protected String model;
    /**
     * Anthropic API 版本头，默认 2023-06-01
     */
    protected String anthropicVersion = API_VERSION;
    /**
     * Anthropic Messages API 强制要求 max_tokens 字段
     */
    protected long maxTokens = DEFAULT_MAX_TOKENS;

    public String getMessagesUrl() {
        return buildMessagesUrl(baseUrl);
    }

    public static String buildMessagesUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            throw new IllegalStateException("anthropic baseUrl is empty, please set baseUrl such as: https://api.anthropic.com");
        }
        String ret = baseUrl.trim();
        while (ret.endsWith("/")) {
            ret = ret.substring(0, ret.length() - 1);
        }
        // 兼容用户传入 https://api.anthropic.com 与 https://api.anthropic.com/v1 两种形式
        if (ret.endsWith(V1_SUFFIX)) {
            return ret + "/messages";
        }
        return ret + MESSAGES_PATH;
    }

    /**
     * 根据标准请求构造 Anthropic /v1/messages 请求体，供非流式与流式实现共用
     */
    public static AnthropicMessageReqDto buildMessageReq(AiRequest req, String model, long maxTokens, boolean stream) {
        if (req == null) {
            throw new IllegalArgumentException("ai request cannot be null");
        }
        if (model == null || model.trim().isEmpty()) {
            throw new IllegalStateException("anthropic model is empty, please set model such as: claude-sonnet-4-5");
        }
        if (maxTokens <= 0) {
            throw new IllegalStateException("anthropic maxTokens must be greater than 0");
        }
        List<AiMessage> messageList = req.getMessageList();
        if (messageList == null || messageList.isEmpty()) {
            throw new IllegalArgumentException("ai request messageList cannot be empty");
        }

        AnthropicMessageReqDto reqDto = new AnthropicMessageReqDto();
        reqDto.setModel(model);
        reqDto.setMax_tokens(maxTokens);
        // 注意：非流式场景不设置 stream，避免向 Anthropic 提交无意义的 false 字段
        reqDto.setStream(stream ? Boolean.TRUE : null);

        String system = AnthropicMessageHelper.toAnthropicSystem(messageList);
        if (system != null && !system.isEmpty()) {
            reqDto.setSystem(system);
        }

        List<AnthropicMessage> messages = AnthropicMessageHelper.toAnthropicMessages(messageList);
        if (messages.isEmpty()) {
            throw new IllegalArgumentException("anthropic messages cannot be empty after conversion");
        }
        reqDto.setMessages(messages);

        List<ToolDefinition> toolList = req.getToolList();
        if (toolList != null) {
            List<AnthropicToolsDefinition> tools = new ArrayList<>();
            for (ToolDefinition tool : toolList) {
                if (tool == null) {
                    continue;
                }
                FunctionJsonSchema jsonSchema = tool.getJsonSchema();
                if (jsonSchema == null) {
                    continue;
                }
                String name = jsonSchema.getName();
                if (name == null || name.trim().isEmpty()) {
                    name = tool.getName();
                }
                if (name == null || name.trim().isEmpty()) {
                    continue;
                }
                String description = jsonSchema.getDescription();
                if (description == null) {
                    description = tool.getDescription();
                }
                if (description == null) {
                    description = "";
                }
                Map<String, Object> inputSchema = jsonSchema.getParameters();
                if (inputSchema == null) {
                    inputSchema = new LinkedHashMap<>();
                    inputSchema.put("type", "object");
                    inputSchema.put("properties", new LinkedHashMap<>());
                }
                tools.add(new AnthropicToolsDefinition(name, description, inputSchema));
            }
            if (!tools.isEmpty()) {
                reqDto.setTools(tools);
            }
        }
        return reqDto;
    }

    @Override
    public AssistantMessage generate(AiRequest req) {
        AnthropicMessageReqDto reqDto = buildMessageReq(req, model, maxTokens, false);

        AnthropicMessageRespDto resp = message(reqDto);
        if (resp == null) {
            throw new IllegalStateException("anthropic response is empty");
        }
        AnthropicError error = resp.getError();
        if (error != null && ((error.getMessage() != null && !error.getMessage().trim().isEmpty())
                || (error.getType() != null && !error.getType().trim().isEmpty()))) {
            throw new IllegalStateException("anthropic request failed: " + error.getType() + ": " + error.getMessage());
        }
        return AnthropicMessageHelper.fromAnthropicAssistantMessage(resp);
    }

    public AnthropicMessageRespDto message(AnthropicMessageReqDto req) {
        if (req == null) {
            throw new IllegalArgumentException("anthropic message request cannot be null");
        }
        try {
            Map<String, Object> reqMap = new HashMap<>();
            ReflectResolver.bean2map(req, reqMap);
            removeHollowFields(reqMap);

            String version = anthropicVersion;
            if (version == null || version.trim().isEmpty()) {
                version = API_VERSION;
            }
            String finalVersion = version;
            RestHttpResponse<AnthropicMessageRespDto> resp = restClient.rest(new RestHttpRequest().toMutator()
                            .set(u -> u::setUrl, getMessagesUrl())
                            .set(u -> u::setMethod, HttpMethodConstants.POST)
                            .set(u -> u::setHeaders, HttpHeaders.create()
                                    .apply(headers -> {
                                        headers.add(HEADER_ANTHROPIC_VERSION, finalVersion);
                                        if (apiKey != null && !apiKey.isEmpty()) {
                                            headers.add(HEADER_API_KEY, apiKey);
                                        }
                                    })
                            )
                            .set(u -> u::setBody, reqMap)
                            .done(),
                    AnthropicMessageRespDto.class);
            return resp.getBody();
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    /**
     * 移除请求中的空字段，避免向 Anthropic 提交无意义的 null/空集合/空Map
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
            } else if (value instanceof String) {
                if (((String) value).isEmpty()) {
                    removeKeys.add(entry.getKey());
                }
            }
        }
        for (String key : removeKeys) {
            reqMap.remove(key);
        }
    }
}
