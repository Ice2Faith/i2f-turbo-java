package i2f.springboot.ops.agent.service;

import i2f.ai.rest.openai.model.HttpOpenAiModelStreamApi;
import i2f.ai.rest.openai.model.HttpOpenAiStreamAiModel;
import i2f.ai.rest.openai.model.data.*;
import i2f.ai.rest.openai.model.data.chunk.OpenAiCompletionChoiceChunk;
import i2f.ai.rest.openai.model.data.chunk.OpenAiCompletionChunkRespDto;
import i2f.ai.std.agent.hitl.factory.HitlModelFactory;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.file.AiFile;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.ai.std.model.stream.data.ToolCallRequestChunk;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.reference.Reference;
import i2f.springboot.ops.agent.data.AgentOperateDto;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 请求级模型工厂（适配基座 {@link HitlModelFactory}）
 * <p>
 * 每次 /stream 请求根据请求参数构建 {@link HitlModelFactory}，由基座 {@code HitlModelInvoker}
 * 通过 {@code HitlAgentContext.modelFactory} 在每轮推理前解析模型；工厂首次创建
 * {@link HttpOpenAiStreamAiModel}（内部持有独立 {@link HttpOpenAiModelStreamApi}）后缓存到
 * {@code session.cache}（transient，不参与序列化），请求结束随会话丢弃，实现多会话模型隔离。
 * <p>
 * 说明：基座 {@link i2f.ai.rest.openai.model.OpenAiMessageHelper#toOpenAiUserMessage} 存在缺陷：
 * 追加 &lt;upload_files&gt; 时使用对象 toString 而非文本内容，且忽略非图片附件。
 * 为保证不修改基座，本工厂通过子类覆写 {@code stream} 使用修正后的消息转换：
 * 文本已由 {@code AgentMessageConverter} 按旧控制器协议拼接好 &lt;upload_files&gt; 清单，
 * 图片附件以 data-url 存放在 {@code UserMessage.files} 中，此处直接组装图文内容项。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc 每请求模型构建工厂
 */
public class AgentModelFactory {

    /**
     * 会话缓存中模型实例的存储键（session.cache 为 transient，不参与序列化，仅用于内存复用）
     */
    public static final String SESSION_CACHE_MODEL_KEY = AgentModelFactory.class.getName() + ".model";

    private AgentModelFactory() {
    }

    /**
     * 构建请求级模型工厂（基座 {@link HitlModelFactory}）：按会话解析并复用模型实例
     * <p>
     * 基座 {@code HitlModelInvoker} 每轮推理都会调用工厂 {@code create(session)}，因此本工厂将创建的
     * 模型实例缓存到 {@code session.cache}（不参与序列化），保证同一会话多轮推理复用同一个模型实例。
     *
     * @param req 本次请求参数（提供 meta.baseUrl/apiKey 与 completion.model）
     * @return 基座模型工厂
     */
    public static HitlModelFactory createFactory(AgentOperateDto req) {
        if (req == null) {
            throw new IllegalArgumentException("request must not be null!");
        }
        String baseUrl = req.getMeta() == null ? null : req.getMeta().getBaseUrl();
        String apiKey = req.getMeta() == null ? null : req.getMeta().getApiKey();
        String model = req.getCompletion() == null ? null : req.getCompletion().getModel();
        return createFactory(baseUrl, apiKey, model);
    }

    /**
     * 构建模型工厂：首次创建后写入 session.cache 复用，避免每轮推理重复构建模型
     */
    public static HitlModelFactory createFactory(String baseUrl, String apiKey, String model) {
        validateConfig(baseUrl, model);
        return session -> {
            if (session == null) {
                throw new IllegalArgumentException("session must not be null!");
            }
            Map<String, Object> cache = session.getCache();
            if (cache != null) {
                Object cached = cache.get(SESSION_CACHE_MODEL_KEY);
                if (cached instanceof AiModel) {
                    return (AiModel) cached;
                }
            }
            synchronized (session) {
                cache = session.getCache();
                if (cache == null) {
                    cache = new ConcurrentHashMap<>();
                    session.setCache(cache);
                }
                Object cached = cache.get(SESSION_CACHE_MODEL_KEY);
                if (cached instanceof AiModel) {
                    return (AiModel) cached;
                }
                HttpOpenAiStreamAiModel created = create(baseUrl, apiKey, model);
                cache.put(SESSION_CACHE_MODEL_KEY, created);
                return created;
            }
        };
    }

    /**
     * 校验模型配置参数
     */
    protected static void validateConfig(String baseUrl, String model) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("meta.baseUrl must not be blank!");
        }
        if (model == null || model.trim().isEmpty()) {
            throw new IllegalArgumentException("completion.model must not be blank!");
        }
    }

    /**
     * 构建本次请求使用的流式模型
     *
     * @param baseUrl OpenAI 兼容接口基础地址（必填）
     * @param apiKey  接口密钥（可为空）
     * @param model   模型名称（必填）
     * @return 独立的流式模型实例
     */
    public static HttpOpenAiStreamAiModel create(String baseUrl, String apiKey, String model) {
        validateConfig(baseUrl, model);
        HttpOpenAiModelStreamApi streamApi = new HttpOpenAiModelStreamApi();
        streamApi.setBaseUrl(baseUrl.trim());
        streamApi.setApiKey(apiKey);
        streamApi.setModel(model.trim());
        return new AgentStreamAiModel(streamApi);
    }

    /**
     * 覆写消息转换的流式模型
     */
    public static class AgentStreamAiModel extends HttpOpenAiStreamAiModel {

        public AgentStreamAiModel(HttpOpenAiModelStreamApi streamApi) {
            super(streamApi);
        }

        @Override
        public void stream(AiRequest req, Consumer<Reference<AssistantMessageChunk>> consumer) {
            OpenAiCompletionReqDto reqDto = new OpenAiCompletionReqDto();
            reqDto.setStream(true);
            reqDto.setStream_options(null);
            reqDto.setModel(getStreamApi().getModel());
            reqDto.setTools(new ArrayList<>());
            reqDto.setMessages(new ArrayList<>());

            List<ToolDefinition> toolList = req.getToolList();
            if (toolList != null) {
                for (ToolDefinition tool : toolList) {
                    if (tool == null) {
                        continue;
                    }
                    reqDto.getTools().add(new OpenAiToolsDefinition(tool.getJsonSchema()));
                }
            }

            reqDto.getMessages().addAll(toOpenAiMessages(req.getMessageList()));

            getStreamApi().completionSse(reqDto, ref -> {
                if (ref.isFinish()) {
                    consumer.accept(Reference.finish());
                    return;
                }
                OpenAiCompletionChunkRespDto dto = ref.get();
                AssistantMessageChunk chunk = toAssistantMessageChunk(dto);
                consumer.accept(Reference.of(chunk));
            });
        }
    }

    /**
     * 将 OpenAI 流式分片转换为基座流式分片
     */
    protected static AssistantMessageChunk toAssistantMessageChunk(OpenAiCompletionChunkRespDto dto) {
        AssistantMessageChunk chunk = new AssistantMessageChunk();
        chunk.setToolCallRequestList(null);
        chunk.setUsage(new AiUsage());
        if (dto == null) {
            return chunk;
        }

        List<OpenAiCompletionChoiceChunk> choices = dto.getChoices();
        if (choices != null && !choices.isEmpty()) {
            OpenAiCompletionChoiceChunk choice = pickFirstChoice(choices);
            if (choice != null) {
                OpenAiAssistantMessageRespDto delta = choice.getDelta();
                if (delta != null) {
                    chunk.setText(delta.getContent());
                    chunk.setThinking(delta.getReasoning_content());
                    chunk.setFinishReason(choice.getFinish_reason());
                    chunk.setToolCallRequestList(toToolCallRequestChunks(delta.getTool_calls()));
                }
            }
        }

        if (dto.getUsage() != null) {
            chunk.getUsage().setInputTokens(dto.getUsage().getPrompt_tokens());
            chunk.getUsage().setOutputTokens(dto.getUsage().getCompletion_tokens());
            chunk.getUsage().setTotalTokens(dto.getUsage().getTotal_tokens());
        }
        return chunk;
    }

    /**
     * 优先选择 index=0 的 choice，否则退回首项
     */
    protected static OpenAiCompletionChoiceChunk pickFirstChoice(List<OpenAiCompletionChoiceChunk> choices) {
        OpenAiCompletionChoiceChunk fallback = null;
        for (OpenAiCompletionChoiceChunk item : choices) {
            if (item == null) {
                continue;
            }
            if (fallback == null) {
                fallback = item;
            }
            if (Integer.valueOf(0).equals(item.getIndex())) {
                return item;
            }
        }
        return fallback;
    }

    /**
     * 转换工具调用增量为基座结构
     */
    protected static List<ToolCallRequestChunk> toToolCallRequestChunks(List<OpenAiToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return null;
        }
        List<ToolCallRequestChunk> ret = new ArrayList<>();
        for (OpenAiToolCall call : toolCalls) {
            if (call == null || call.getFunction() == null) {
                continue;
            }
            ToolCallRequestChunk item = new ToolCallRequestChunk();
            item.setIndex(call.getIndex());
            item.setId(call.getId());
            item.setName(call.getFunction().getName());
            item.setArguments(call.getFunction().getArguments());
            ret.add(item);
        }
        return ret.isEmpty() ? null : ret;
    }

    /**
     * 基座消息列表转换为 OpenAI 请求消息列表（修正版）
     */
    protected static List<OpenAiMessage> toOpenAiMessages(List<AiMessage> messageList) {
        List<OpenAiMessage> ret = new ArrayList<>();
        if (messageList == null) {
            return ret;
        }
        for (AiMessage item : messageList) {
            if (item == null) {
                continue;
            }
            OpenAiMessage converted = toOpenAiMessage(item);
            if (converted != null) {
                ret.add(converted);
            }
        }
        return ret;
    }

    /**
     * 单条基座消息转换为 OpenAI 消息（修正 OpenAiMessageHelper 缺陷）
     */
    protected static OpenAiMessage toOpenAiMessage(AiMessage item) {
        if (item instanceof UserMessage) {
            return toOpenAiUserMessage((UserMessage) item);
        }
        if (item instanceof SystemMessage) {
            return new OpenAiSystemMessage(((SystemMessage) item).getText());
        }
        if (item instanceof AssistantMessage) {
            return toOpenAiAssistantMessage((AssistantMessage) item);
        }
        if (item instanceof ToolMessage) {
            ToolMessage msg = (ToolMessage) item;
            return new OpenAiToolMessage(msg.getId(), msg.getText());
        }
        return null;
    }

    /**
     * UserMessage → OpenAI 消息：
     * 无图片附件时返回纯文本；有图片附件时返回图文内容项（文本已包含 upload_files 清单）
     */
    protected static OpenAiMessage toOpenAiUserMessage(UserMessage msg) {
        List<AiFile> files = msg.getFiles();
        if (files == null || files.isEmpty()) {
            return new OpenAiUserMessage(msg.getText());
        }
        OpenAiRichUserMessage richUser = new OpenAiRichUserMessage(new ArrayList<>());
        richUser.getContent().add(new OpenAiUserContentText(msg.getText()));
        for (AiFile file : files) {
            if (file == null || file.getUrl() == null) {
                continue;
            }
            richUser.getContent().add(new OpenAiUserContentImageUrl(file.getUrl()));
        }
        return richUser;
    }

    /**
     * AssistantMessage → OpenAI 消息（保留工具调用列表）
     */
    protected static OpenAiAssistantMessage toOpenAiAssistantMessage(AssistantMessage msg) {
        OpenAiAssistantMessage dto = new OpenAiAssistantMessage(msg.getText());
        List<ToolCallRequest> calls = msg.getToolCallRequestList();
        if (calls == null || calls.isEmpty()) {
            return dto;
        }
        List<OpenAiToolCall> toolCalls = new ArrayList<>();
        for (ToolCallRequest call : calls) {
            if (call == null) {
                continue;
            }
            OpenAiToolCallFunction function = new OpenAiToolCallFunction(call.getName(), call.getArguments());
            toolCalls.add(new OpenAiToolCall(call.getId(), function));
        }
        if (!toolCalls.isEmpty()) {
            dto.setTool_calls(toolCalls);
        }
        return dto;
    }
}
