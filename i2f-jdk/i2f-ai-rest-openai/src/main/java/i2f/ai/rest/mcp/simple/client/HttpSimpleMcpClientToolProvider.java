package i2f.ai.rest.mcp.simple.client;

import i2f.ai.rest.mcp.simple.HttpSimpleMcpConstants;
import i2f.ai.rest.mcp.simple.client.data.SimpleMcpToolListRespDto;
import i2f.ai.rest.mcp.simple.data.McpCallPayloadDto;
import i2f.ai.std.mcp.McpToolProvider;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolCallContextHolder;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.definition.impl.DefaultToolDefinition;
import i2f.mutator.BaseMutator;
import i2f.net.http.consts.HttpMethodConstants;
import i2f.net.http.data.HttpHeaders;
import i2f.net.http.rest.IRestClient;
import i2f.net.http.rest.data.RestHttpRequest;
import i2f.net.http.rest.data.RestHttpResponse;
import i2f.net.http.rest.impl.HttpProcessorRestClient;
import i2f.resp.ApiCode;
import i2f.resp.ApiResp;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import i2f.serialize.str.json.impl.JsonGenerator;
import lombok.Data;
import lombok.NoArgsConstructor;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * @author Ice2Faith
 * @date 2026/7/13 10:23
 * @desc
 */
@Data
@NoArgsConstructor
public class HttpSimpleMcpClientToolProvider implements McpToolProvider, BaseMutator<HttpSimpleMcpClientToolProvider> {
    protected IRestClient restClient = new HttpProcessorRestClient();
    protected IJsonSerializer jsonSerializer = new Json2Serializer();
    protected String baseUrl;

    protected String appId;
    protected String appKey;
    protected String hmacName = HttpSimpleMcpConstants.DEFAULT_HMAC_NAME;

    protected String name;
    protected String description;

    protected long expireTtl = TimeUnit.MINUTES.toMillis(5);
    protected final CopyOnWriteArrayList<ToolDefinition> cache = new CopyOnWriteArrayList<>();
    protected final AtomicLong expireTs = new AtomicLong(0);
    protected final AtomicBoolean hasCache = new AtomicBoolean(false);
    protected final ReentrantLock lock = new ReentrantLock();

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getDescription() {
        return description;
    }

    public String mergeUrl(String baseUrl, String subPath) {
        if (baseUrl.endsWith("/")) {
            if (subPath.startsWith("/")) {
                return baseUrl + subPath.substring(1);
            } else {
                return baseUrl + subPath;
            }
        } else {
            if (subPath.startsWith("/")) {
                return baseUrl + subPath;
            } else {
                return baseUrl + "/" + subPath;
            }
        }
    }

    protected void applyHeader(HttpHeaders headers, McpCallPayloadDto payloadDto) {
        try {
            headers.add(HttpSimpleMcpConstants.HEADER_APP_ID, appId);

            String timestamp = Long.toString(System.currentTimeMillis() / 1000, 16);
            headers.add(HttpSimpleMcpConstants.HEADER_APP_DATE, timestamp);

            String nonce = UUID.randomUUID().toString().replace("-", "");
            headers.add(HttpSimpleMcpConstants.HEADER_APP_NONCE, nonce);

            SecretKey skey = new SecretKeySpec(appKey.getBytes(StandardCharsets.UTF_8), hmacName);
            Mac mac = Mac.getInstance(hmacName);
            mac.init(skey);
            String payload = appId + "#" + timestamp + "#" + nonce;
            if (payloadDto != null) {
                if (payloadDto.getContent() != null && !payloadDto.getContent().isEmpty()) {
                    payload += "#" + payloadDto.getContent();
                }
                if (payloadDto.getContext() != null && !payloadDto.getContext().isEmpty()) {
                    payload += "#" + payloadDto.getContext();
                }
            }
            mac.update(payload.getBytes(StandardCharsets.UTF_8));
            byte[] bytes = mac.doFinal();
            String sign = Base64.getEncoder().encodeToString(bytes);
            headers.add(HttpSimpleMcpConstants.HEADER_APP_SIGN, sign);
        } catch (Exception e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    @Override
    public List<ToolDefinition> listTools() {
        if (hasCache.get() && System.currentTimeMillis() < expireTs.get()) {
            return new ArrayList<>(cache);
        }
        lock.lock();
        try {
            RestHttpResponse<SimpleMcpToolListRespDto> resp = restClient.rest(new RestHttpRequest().toMutator()
                    .set(u -> u::setUrl, mergeUrl(baseUrl, HttpSimpleMcpConstants.URL_PATH_GET_TOOLS))
                    .set(u -> u::setMethod, HttpMethodConstants.GET)
                    .set(u -> u::setHeaders, HttpHeaders.create()
                            .apply(headers -> applyHeader(headers, null))
                    )
                    .done(), SimpleMcpToolListRespDto.class);
            SimpleMcpToolListRespDto dto = resp.getBody();
            if (dto.getCode() != ApiCode.SUCCESS) {
                throw new IllegalStateException("get tools error: " + dto.getMsg());
            }
            List<DefaultToolDefinition> list = dto.getData();

            cache.clear();
            cache.addAll(list);
            expireTs.set(System.currentTimeMillis() + expireTtl);
            hasCache.set(true);

            return new ArrayList<>(list);
        } catch (Exception e) {
            if (e instanceof RuntimeException) {
                throw (RuntimeException) e;
            }
            throw new IllegalStateException(e.getMessage(), e);
        } finally {
            lock.unlock();
        }
    }

    public ToolDefinition getRequestToolDefinition(ToolBaseCallRequest request) {
        List<ToolDefinition> tools = listTools();
        for (ToolDefinition tool : tools) {
            if (tool.getName().equals(request.getName())) {
                return tool;
            }
        }
        return null;
    }

    @Override
    public boolean support(ToolBaseCallRequest request) {
        return null != getRequestToolDefinition(request);
    }

    @Override
    public Object callTool(ToolBaseCallRequest request) throws Throwable {
        ToolDefinition tool = getRequestToolDefinition(request);
        Set<String> tags = tool == null ? null : tool.getTags();
        int tryCount = 1;
        double sleepTs = 300;
        if (tags != null && tags.contains(AiTags.RETRYABLE_VALUE)) {
            tryCount = 3;
        }
        Throwable lex = null;

        while (tryCount > 0) {
            try {
                try {
                    ToolBaseCallRequest reqBody = new ToolBaseCallRequest().toMutator()
                            .set(e -> e::setId, request.getId())
                            .set(e -> e::setName, request.getName())
                            .set(e -> e::setArguments, request.getArguments())
                            .done();
                    String content = jsonSerializer.serialize(reqBody);
                    McpCallPayloadDto payloadDto = new McpCallPayloadDto();
                    payloadDto.setContent(content);
                    Map<String, Object> contextMap = ToolCallContextHolder.copyOf();
                    String context = createPayloadContextSerializer().serialize(contextMap);
                    payloadDto.setContext(context);

                    RestHttpResponse<ApiResp> resp = restClient.rest(new RestHttpRequest().toMutator()
                            .set(u -> u::setUrl, mergeUrl(baseUrl, HttpSimpleMcpConstants.URL_PATH_CALL_TOOL))
                            .set(u -> u::setMethod, HttpMethodConstants.POST)
                            .set(u -> u::setHeaders, HttpHeaders.create()
                                    .apply(headers -> applyHeader(headers, payloadDto))
                            )
                            .set(u -> u::setBody, payloadDto)
                            .done(), ApiResp.class);
                    ApiResp<?> dto = resp.getBody();
                    if (dto.getCode() != ApiCode.SUCCESS) {
                        throw new IllegalStateException("call tools error: " + dto.getMsg());
                    }
                    return dto.getData();
                } catch (Exception e) {
                    if (e instanceof RuntimeException) {
                        throw (RuntimeException) e;
                    }
                    throw new IllegalStateException(e.getMessage(), e);
                }
            } catch (Throwable e) {
                lex = e;
            }
            tryCount--;
            if (tryCount <= 0) {
                break;
            }
            try {
                Thread.sleep((long) sleepTs);
            } catch (Exception e) {
                // ignore
            }
            sleepTs += 1200;
        }
        if (lex != null) {
            throw lex;
        }
        throw new IllegalStateException("un-support tool call request!");
    }

    public IJsonSerializer createPayloadContextSerializer() {
        JsonGenerator generator = new JsonGenerator();
        generator.setJumpError(true);
        generator.setNullExclude(true);
        return new Json2Serializer(generator);
    }
}
