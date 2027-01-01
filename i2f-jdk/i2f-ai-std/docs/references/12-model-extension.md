# 12 模型契约与扩展

## 契约(AiModel / StreamAiModel)

基座只依赖两个模型契约(i2f-ai-std):

| 契约              | 方法                                         | 说明                                             |
|-----------------|--------------------------------------------|------------------------------------------------|
| `AiModel`       | `AssistantMessage generate(AiRequest req)` | 非流式一次生成,返回 assistant 消息(可携带 toolCalls / usage) |
| `StreamAiModel` | 流式接口 + `fromChunk` 分片合并                    | 流式增量,分片含 text / thinking / toolCallRequestList |

请求/消息模型:

- `AiRequest`:消息列表等模型入参;
- `AiMessage` 族:user / assistant / system / tool,含 `ToolCallRequest`(id/name/arguments)。

## 扩展实现(i2f-ai-rest-openai)

| 家族        | 实现                                                                       | 说明                                                                     |
|-----------|--------------------------------------------------------------------------|------------------------------------------------------------------------|
| openai    | `HttpOpenAiAiModel` / `HttpOpenAiStreamAiModel` / `OpenAiMessageHelper`  | OpenAI 兼容 HTTP(SSE 流式),base-url 可指向任意兼容端点(如 dashscope compatible-mode) |
| anthropic | `AnthropicAiModel` / `AnthropicStreamAiModel` / `AnthropicMessageHelper` | Anthropic API                                                          |
| ollama    | `HttpOllamaAiModel` / `HttpOllamaStreamAiModel` / `OllamaMessageHelper`  | 本地 Ollama                                                              |
| RAG 侧     | `HttpOpenAiRagEmbeddingModel` / `HttpOpenAiRagRerankModel`               | 嵌入与重排模型                                                                |

每个家族采用同一模式:**Model(契约实现)+ StreamApi(传输)+ MessageHelper(消息/工具 DTO 双向转换)+ data DTO 包**。
此外 `i2f.ai.rest.mcp.*` 提供 MCP 协议 DTO 与 Simple MCP 客户端/服务端实现([09](09-mcp.md))。

## 消息转换路径

`HitlMessage` ↔ `AiMessage`:经 `MessageCodec` 插件(默认直通),
各家族 `MessageHelper` 负责 `AiMessage` ↔ 外部 API DTO 的转换。

```mermaid
flowchart LR
    A["HitlMessage"] -->|"MessageCodec 插件"| B["AiMessage"]
    B -->|"MessageHelper 家族转换"| C["外部 API DTO(HTTP 请求/响应)"]
    C -->|"MessageHelper 家族转换"| B
    B -->|"MessageCodec 插件"| A
```

## 如何接入新模型

1. 实现 `AiModel`(推荐同时实现 `StreamAiModel`,以获得 `echo_assistant_delta` 打字机事件);
2. 复用或仿照 `MessageHelper` 模式完成消息/工具定义转换;
3. SpringBoot 下参考 `AiModelAutoConfiguration` 增加条件 Bean:
   多个模型实现同时存在时,**先启用者胜**(`@ConditionalOnMissingBean(AiModel.class)`)
   ,详见 [13](13-springboot-integration.md)。

## 示例(直接调用)

```java
HttpOpenAiAiModel model = new HttpOpenAiAiModel();
model.

setBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1");
model.

setApiKey(System.getenv("AI_API_KEY"));
        model.

setModel("qwen-plus");

AiRequest req = new AiRequest().add(AiMessage.user("你好"));
AssistantMessage resp = model.generate(req);
```
