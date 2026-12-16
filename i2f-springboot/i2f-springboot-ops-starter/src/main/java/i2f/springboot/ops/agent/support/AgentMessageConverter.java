package i2f.springboot.ops.agent.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import i2f.ai.rest.openai.model.data.*;
import i2f.ai.rest.openai.model.data.chunk.OpenAiCompletionChoiceChunk;
import i2f.ai.rest.openai.model.data.chunk.OpenAiCompletionChunkRespDto;
import i2f.ai.std.agent.hitl.HitlMessage;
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
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.ToolRawHelper;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.image.common.ImageCompressor;
import i2f.springboot.ops.openai.data.OpenAiMessageVo;
import i2f.springboot.ops.openai.data.OpenAiOperateDto;
import i2f.springboot.ops.openai.data.OpenAiToolDefinitionDto;
import i2f.springboot.ops.openai.properties.OpenAiOpsProperties;
import i2f.springboot.ops.openai.tool.impl.TmpFileTools;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 消息与数据转换器
 * <p>
 * 前端 OpenAI 兼容结构 <-> 基座 Hitl/消息模型的双向转换：
 * <ul>
 *     <li>入参：{@link OpenAiMessageVo} → {@link HitlMessage}（user 附件/视觉图片逻辑完全对齐旧控制器）</li>
 *     <li>出参：基座流式分片/完整消息 → OpenAI 兼容 chunk/消息/usage/tool_calls/tool 定义</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc 消息与数据转换器
 */
@Slf4j
public class AgentMessageConverter {

    protected static final String CHUNK_ID = "chatcmpl-agent";
    protected static final String CHUNK_OBJECT = "chat.completion.chunk";
    protected static final String UPLOAD_FILES_PREFIX = "\n\n<upload_files>\n";
    protected static final String UPLOAD_FILES_SUFFIX = "\n</upload_files>";

    /**
     * 视觉模型直接内嵌支持的图片后缀
     */
    protected static final List<String> VISION_IMAGE_SUFFIXES =
            Arrays.asList(".png", ".jpg", ".jpeg", ".webp", ".bmp");

    protected final ObjectMapper objectMapper;
    protected final TmpFileTools tmpFileTools;
    protected final OpenAiOpsProperties properties;

    public AgentMessageConverter(ObjectMapper objectMapper,
                                 TmpFileTools tmpFileTools,
                                 OpenAiOpsProperties properties) {
        if (objectMapper == null) {
            throw new IllegalArgumentException("objectMapper must not be null!");
        }
        this.objectMapper = objectMapper;
        this.tmpFileTools = tmpFileTools;
        this.properties = properties;
    }

    // ///////////////////////////////////////////////
    // 入参转换：前端消息 -> HitlMessage

    /**
     * 前端消息项转换为基座 HitlMessage
     *
     * @param item           前端消息项
     * @param req            请求参数（视觉开关等）
     * @param hasAttachFiles 附件标记（存在附件时置 true）
     * @return 基座消息，非标准类型返回 null
     */
    public HitlMessage toHitlMessage(OpenAiMessageVo item,
                                     OpenAiOperateDto req,
                                     AtomicBoolean hasAttachFiles) throws Exception {
        return toHitlMessage(item, req, hasAttachFiles, null);
    }

    /**
     * 前端消息项转换为基座 HitlMessage（可附加从原始 JSON 提取的 reasoning_content）
     *
     * @param reasoningContent 助手消息的 reasoning_content（DTO 无该字段时由原始 JSON 提取补充）
     */
    public HitlMessage toHitlMessage(OpenAiMessageVo item,
                                     OpenAiOperateDto req,
                                     AtomicBoolean hasAttachFiles,
                                     String reasoningContent) throws Exception {
        if (item == null || item.getType() == null || item.getType().isEmpty()) {
            return null;
        }
        String type = item.getType();
        if (OpenAiConsts.USER.equals(type)) {
            UserMessage user = convertUserMessage(item, req, hasAttachFiles);
            if (user == null) {
                return null;
            }
            return HitlMessage.fromAiMessage(user);
        }
        if (OpenAiConsts.SYSTEM.equals(type)) {
            OpenAiSystemMessage system = item.getSystem();
            if (system == null) {
                return null;
            }
            return HitlMessage.fromAiMessage(new SystemMessage(system.getContent()));
        }
        if (OpenAiConsts.ASSISTANT.equals(type)) {
            AssistantMessage assistant = convertAssistantMessage(item.getAssistant(), reasoningContent);
            if (assistant == null) {
                return null;
            }
            return HitlMessage.fromAiMessage(assistant);
        }
        if (OpenAiConsts.TOOL.equals(type)) {
            OpenAiToolMessage tool = item.getTool();
            if (tool == null) {
                return null;
            }
            return HitlMessage.fromAiMessage(new ToolMessage(tool.getTool_call_id(), tool.getContent()));
        }
        return null;
    }

    protected AssistantMessage convertAssistantMessage(OpenAiAssistantMessage assistant, String reasoningContent) {
        if (assistant == null) {
            return null;
        }
        AssistantMessage ret = new AssistantMessage();
        ret.setText(assistant.getContent());
        if (reasoningContent != null && !reasoningContent.isEmpty()) {
            ret.setThinking(reasoningContent);
        }
        List<OpenAiToolCall> calls = assistant.getTool_calls();
        if (calls != null && !calls.isEmpty()) {
            List<ToolCallRequest> requestList = new ArrayList<>();
            for (OpenAiToolCall call : calls) {
                if (call == null) {
                    continue;
                }
                OpenAiToolCallFunction function = call.getFunction();
                ToolCallRequest request = new ToolCallRequest();
                request.setId(call.getId());
                request.setName(function == null ? null : function.getName());
                request.setArguments(function == null ? null : function.getArguments());
                request.setRawRequest(call);
                requestList.add(request);
            }
            ret.setToolCallRequestList(requestList);
            ret.setFinishReason(AssistantMessage.FinishReason.TOOL_CALL);
        } else {
            ret.setFinishReason(AssistantMessage.FinishReason.STOP);
        }
        return ret;
    }

    /**
     * 复刻旧控制器 convertOpenAiUserMessage：
     * <ul>
     *     <li>视觉开关开启时：遍历附件生成 filesList，图片压缩后 base64 data-url 内嵌（rich user content），写入 UserMessage.files</li>
     *     <li>存在附件时：向用户文本追加 &lt;upload_files&gt; JSON 清单（保留旧行为：仅视觉分支填充 filesList）</li>
     * </ul>
     */
    protected UserMessage convertUserMessage(OpenAiMessageVo item,
                                             OpenAiOperateDto req,
                                             AtomicBoolean hasAttachFiles) throws Exception {
        OpenAiMessage user = item.getUser();
        if (user == null) {
            return null;
        }

        List<AiFile> userFiles = new ArrayList<>();
        List<Map<String, Object>> filesList = new ArrayList<>();
        List<TmpFileTools.UploadTmpFileMetadata> attachFiles = item.getAttachFiles();
        if (attachFiles != null && !attachFiles.isEmpty()) {
            boolean vision = req != null && req.isEnableVisionImage();
            if (vision) {
                Map<Integer, TmpFileTools.UploadTmpFileMetadata> imageFiles = new LinkedHashMap<>();
                for (int i = 0; i < attachFiles.size(); i++) {
                    TmpFileTools.UploadTmpFileMetadata metadata = attachFiles.get(i);
                    if (metadata == null) {
                        continue;
                    }
                    filesList.add(metadata.toMap());
                    String suffix = resolveSuffix(metadata.getFileName());
                    if (VISION_IMAGE_SUFFIXES.contains(suffix)) {
                        imageFiles.put(i, metadata);
                    }
                }

                if (!imageFiles.isEmpty()) {
                    if (tmpFileTools == null) {
                        throw new IllegalStateException("manager not enable tmp file upload feature.");
                    }
                    OpenAiRichUserMessage richUser = new OpenAiRichUserMessage(new ArrayList<>());
                    richUser.getContent().add(new OpenAiUserContentText(user.content()));

                    for (Map.Entry<Integer, TmpFileTools.UploadTmpFileMetadata> entry : imageFiles.entrySet()) {
                        Integer index = entry.getKey();
                        TmpFileTools.UploadTmpFileMetadata metadata = entry.getValue();
                        Map<String, Object> map = filesList.get(index);
                        // 将消息的位置添加到附件内容中，为了模型能够对应图片
                        map.put("imageIndex", richUser.getContent().size());

                        File imageFile = tmpFileTools.getFileByUrl(metadata.getFileUrl());
                        File outputFile = new File(imageFile.getParentFile(), "compress.jpg");
                        File compressFile = outputFile;
                        // 输出图片不存在说明尚未压缩；已存在则复用之前压缩结果
                        if (!outputFile.exists()) {
                            OpenAiOpsProperties.VisionOptions visionOptions = properties.getVision();
                            double quality = ImageCompressor.compressImage(imageFile, outputFile,
                                    visionOptions.getImageMaxSizeKb(), visionOptions.getImageMaxDimension());
                            compressFile = quality < 0 ? imageFile : outputFile;
                        }
                        String dataUrl = ImageCompressor.imageFileToBase64DataUrl(compressFile);
                        richUser.getContent().add(new OpenAiUserContentImageUrl(dataUrl));

                        AiFile aiFile = new AiFile();
                        aiFile.setFileName(metadata.getFileName());
                        aiFile.setSizeInBytes(compressFile.length());
                        aiFile.setUrl(dataUrl);
                        userFiles.add(aiFile);
                    }

                    user = richUser;
                }
            }

            // 有上传文件时，按旧逻辑动态追加到用户消息文本中
            String appendText = UPLOAD_FILES_PREFIX
                    + objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(filesList)
                    + UPLOAD_FILES_SUFFIX;
            user = appendTextToUserMessage(user, appendText);

            if (hasAttachFiles != null) {
                hasAttachFiles.set(true);
            }
        }

        UserMessage ret = new UserMessage(user.content());
        if (!userFiles.isEmpty()) {
            ret.setFiles(userFiles);
        }
        return ret;
    }

    protected String resolveSuffix(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return "";
        }
        int idx = fileName.lastIndexOf(".");
        if (idx < 0) {
            return "";
        }
        return fileName.substring(idx).toLowerCase();
    }

    protected OpenAiMessage appendTextToUserMessage(OpenAiMessage user, String appendText) {
        if (user instanceof OpenAiRichUserMessage) {
            OpenAiRichUserMessage msg = (OpenAiRichUserMessage) user;
            List<OpenAiUserContent> list = msg.getContent();
            for (OpenAiUserContent contentItem : list) {
                if (contentItem instanceof OpenAiUserContentText) {
                    OpenAiUserContentText textContent = (OpenAiUserContentText) contentItem;
                    textContent.setText((textContent.getText() == null ? "" : textContent.getText()) + appendText);
                }
            }
        } else if (user instanceof OpenAiUserMessage) {
            OpenAiUserMessage msg = (OpenAiUserMessage) user;
            msg.setContent((msg.getContent() == null ? "" : msg.getContent()) + appendText);
        }
        return user;
    }

    // ///////////////////////////////////////////////
    // 出参转换：基座模型 -> 前端 OpenAI 兼容结构

    /**
     * 流式增量分片 -> OpenAI chunk 结构
     */
    public OpenAiCompletionChunkRespDto toCompletionChunk(AssistantMessageChunk chunk, String model) {
        if (chunk == null) {
            return null;
        }
        OpenAiCompletionChunkRespDto ret = new OpenAiCompletionChunkRespDto();
        ret.setId(CHUNK_ID);
        ret.setObject(CHUNK_OBJECT);
        ret.setCreated(System.currentTimeMillis() / 1000);
        ret.setModel(model);

        OpenAiAssistantMessageRespDtoBuilder delta = new OpenAiAssistantMessageRespDtoBuilder(chunk);
        OpenAiCompletionChoiceChunk choice = new OpenAiCompletionChoiceChunk();
        choice.setIndex(0);
        choice.setDelta(delta.build());
        choice.setFinish_reason(chunk.getFinishReason());

        List<OpenAiCompletionChoiceChunk> choices = new ArrayList<>(1);
        choices.add(choice);
        ret.setChoices(choices);

        OpenAiCompletionUsage usage = toCompletionUsage(chunk.getUsage());
        if (usage != null) {
            ret.setUsage(usage);
        }
        return ret;
    }

    /**
     * 内部辅助：构建 delta（避免主方法过长）
     */
    protected class OpenAiAssistantMessageRespDtoBuilder {
        private final AssistantMessageChunk chunk;

        protected OpenAiAssistantMessageRespDtoBuilder(AssistantMessageChunk chunk) {
            this.chunk = chunk;
        }

        protected i2f.ai.rest.openai.model.data.OpenAiAssistantMessageRespDto build() {
            i2f.ai.rest.openai.model.data.OpenAiAssistantMessageRespDto delta =
                    new i2f.ai.rest.openai.model.data.OpenAiAssistantMessageRespDto();
            if (chunk.getText() != null) {
                delta.setContent(chunk.getText());
            }
            if (chunk.getThinking() != null) {
                delta.setReasoning_content(chunk.getThinking());
            }
            List<ToolCallRequestChunk> requestChunks = chunk.getToolCallRequestList();
            if (requestChunks != null && !requestChunks.isEmpty()) {
                List<OpenAiToolCall> calls = new ArrayList<>();
                for (ToolCallRequestChunk requestChunk : requestChunks) {
                    if (requestChunk == null) {
                        continue;
                    }
                    OpenAiToolCallFunction function =
                            new OpenAiToolCallFunction(requestChunk.getName(), requestChunk.getArguments());
                    OpenAiToolCall call = new OpenAiToolCall(requestChunk.getId(), function);
                    call.setIndex(requestChunk.getIndex());
                    calls.add(call);
                }
                if (!calls.isEmpty()) {
                    delta.setTool_calls(calls);
                }
            }
            return delta;
        }
    }

    /**
     * 基座工具调用请求 -> OpenAI tool_calls 项
     */
    public OpenAiToolCall toOpenAiToolCall(ToolCallRequest call) {
        if (call == null) {
            return null;
        }
        OpenAiToolCallFunction function = new OpenAiToolCallFunction(call.getName(), call.getArguments());
        return new OpenAiToolCall(call.getId(), function);
    }

    /**
     * 基座完整助手消息 -> OpenAI assistant 消息
     */
    public OpenAiAssistantMessage toOpenAiAssistantMessage(AssistantMessage msg) {
        if (msg == null) {
            return null;
        }
        OpenAiAssistantMessage ret = new OpenAiAssistantMessage(msg.getText());
        List<ToolCallRequest> requestList = msg.getToolCallRequestList();
        if (requestList != null && !requestList.isEmpty()) {
            List<OpenAiToolCall> calls = new ArrayList<>();
            for (ToolCallRequest request : requestList) {
                OpenAiToolCall call = toOpenAiToolCall(request);
                if (call != null) {
                    calls.add(call);
                }
            }
            if (!calls.isEmpty()) {
                ret.setTool_calls(calls);
            }
        }
        return ret;
    }

    /**
     * 基座 usage -> OpenAI usage（全空返回 null）
     */
    public OpenAiCompletionUsage toCompletionUsage(AiUsage usage) {
        if (usage == null) {
            return null;
        }
        if (usage.getInputTokens() == null
                && usage.getOutputTokens() == null
                && usage.getTotalTokens() == null) {
            return null;
        }
        OpenAiCompletionUsage ret = new OpenAiCompletionUsage();
        ret.setPrompt_tokens(usage.getInputTokens());
        ret.setCompletion_tokens(usage.getOutputTokens());
        ret.setTotal_tokens(usage.getTotalTokens());
        return ret;
    }

    /**
     * 基座工具定义 -> 前端展示用工具定义 DTO
     */
    public OpenAiToolDefinitionDto toToolDefinitionDto(ToolDefinition tool) {
        if (tool == null) {
            return null;
        }
        OpenAiToolDefinitionDto dto = new OpenAiToolDefinitionDto();
        dto.setName(tool.getName());
        dto.setDescription(tool.getDescription());
        ToolRawDefinition rawTool = ToolRawHelper.extractRawDefinition(tool);
        if (rawTool != null) {
            dto.setParameterNames(rawTool.getParameterNames());
            dto.setTags(rawTool.getTags());
            if (rawTool.getBindClass() != null) {
                dto.setBindClass(rawTool.getBindClass().getSimpleName());
            }
            if (rawTool.getBindMethod() != null) {
                dto.setBindMethod(rawTool.getBindMethod().getName());
            }
        }
        return dto;
    }

    /**
     * 模型请求载荷 -> 兼容旧前端展示的 OpenAI completion 结构（调试回显）
     */
    public Map<String, Object> toRequestPayload(AiRequest request, String model) {
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("model", model);
        ret.put("stream", true);

        List<Map<String, Object>> messages = new ArrayList<>();
        if (request != null && request.getMessageList() != null) {
            for (AiMessage msg : request.getMessageList()) {
                if (msg == null) {
                    continue;
                }
                Map<String, Object> item = toMessageMap(msg);
                if (item != null) {
                    messages.add(item);
                }
            }
        }
        ret.put("messages", messages);

        List<Map<String, Object>> tools = new ArrayList<>();
        if (request != null && request.getToolList() != null) {
            for (ToolDefinition tool : request.getToolList()) {
                if (tool == null) {
                    continue;
                }
                Map<String, Object> function = new LinkedHashMap<>();
                function.put("name", tool.getName());
                function.put("description", tool.getDescription());
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("type", "function");
                item.put("function", function);
                tools.add(item);
            }
        }
        ret.put("tools", tools);
        return ret;
    }

    protected Map<String, Object> toMessageMap(AiMessage msg) {
        Map<String, Object> ret = new LinkedHashMap<>();
        if (msg instanceof SystemMessage) {
            SystemMessage system = (SystemMessage) msg;
            ret.put("role", "system");
            ret.put("content", system.getText());
            return ret;
        }
        if (msg instanceof UserMessage) {
            UserMessage user = (UserMessage) msg;
            ret.put("role", "user");
            ret.put("content", user.getText());
            if (user.getFiles() != null && !user.getFiles().isEmpty()) {
                List<Map<String, Object>> files = new ArrayList<>();
                for (AiFile file : user.getFiles()) {
                    if (file == null) {
                        continue;
                    }
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("fileName", file.getFileName());
                    item.put("sizeInBytes", file.getSizeInBytes());
                    item.put("contentType", file.getContentType());
                    files.add(item);
                }
                ret.put("files", files);
            }
            return ret;
        }
        if (msg instanceof AssistantMessage) {
            AssistantMessage assistant = (AssistantMessage) msg;
            ret.put("role", "assistant");
            ret.put("content", assistant.getText());
            if (assistant.getThinking() != null && !assistant.getThinking().isEmpty()) {
                ret.put("reasoning_content", assistant.getThinking());
            }
            List<Map<String, Object>> calls = new ArrayList<>();
            if (assistant.getToolCallRequestList() != null) {
                for (ToolCallRequest request : assistant.getToolCallRequestList()) {
                    if (request == null) {
                        continue;
                    }
                    Map<String, Object> function = new LinkedHashMap<>();
                    function.put("name", request.getName());
                    function.put("arguments", request.getArguments());
                    Map<String, Object> call = new LinkedHashMap<>();
                    call.put("id", request.getId());
                    call.put("type", "function");
                    call.put("function", function);
                    calls.add(call);
                }
            }
            if (!calls.isEmpty()) {
                ret.put("tool_calls", calls);
            }
            return ret;
        }
        if (msg instanceof ToolMessage) {
            ToolMessage tool = (ToolMessage) msg;
            ret.put("role", "tool");
            ret.put("tool_call_id", tool.getId());
            ret.put("content", tool.getText());
            return ret;
        }
        return null;
    }

    /**
     * 从工具消息中提取 function 引用（可能为空）
     */
    public OpenAiToolCallFunction toToolCallFunction(ToolCallRequest request) {
        if (request == null) {
            return null;
        }
        return new OpenAiToolCallFunction(request.getName(), request.getArguments());
    }

    /**
     * 空文件列表常量（供适配器构建事件）
     */
    public List<TmpFileTools.UploadTmpFileMetadata> emptyAttachFiles() {
        return Collections.emptyList();
    }

    /**
     * 构建简单的内部工具函数（避免外部直接依赖匿名构造）
     */
    public OpenAiToolCallFunction newToolCallFunction(String name, String arguments) {
        return new OpenAiToolCallFunction(name, arguments);
    }

    /**
     * 构建消息 VO（工具/系统事件载体）
     */
    public OpenAiMessageVo buildMessageVo(String type) {
        OpenAiMessageVo vo = new OpenAiMessageVo();
        vo.setType(type);
        return vo;
    }

    /**
     * 构建系统消息负载
     */
    public OpenAiSystemMessage buildSystemMessage(String content) {
        return new OpenAiSystemMessage(content);
    }

    /**
     * 空 map 常量（供 usage 等使用）
     */
    public Map<String, Object> emptyMap() {
        return new HashMap<>();
    }
}
