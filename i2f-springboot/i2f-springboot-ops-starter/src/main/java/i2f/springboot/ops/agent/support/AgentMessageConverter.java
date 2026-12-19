package i2f.springboot.ops.agent.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.file.AiFile;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.ToolRawHelper;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.image.common.ImageCompressor;
import i2f.springboot.ops.agent.data.AgentEventTypes;
import i2f.springboot.ops.agent.data.AiMessageVo;
import i2f.springboot.ops.agent.data.AiOperateDto;
import i2f.springboot.ops.agent.data.AiToolDefinitionDto;
import i2f.springboot.ops.openai.properties.OpenAiOpsProperties;
import i2f.springboot.ops.openai.tool.impl.TmpFileTools;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 消息与数据转换器（基座消息语义）
 * <p>
 * 前端消息载体 {@link AiMessageVo} 内部直接承载基座 {@code AiMessage} 子类：
 * <ul>
 *     <li>入参：{@link AiMessageVo} → {@link HitlMessage}（含 user 附件处理与视觉图片内嵌）</li>
 *     <li>出参：基座工具定义/请求载荷的回显转换</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc 消息与数据转换器
 */
@Slf4j
public class AgentMessageConverter {

    /**
     * 用户文本附件清单前缀
     */
    protected static final String UPLOAD_FILES_PREFIX = "\n\n<upload_files>\n";
    /**
     * 用户文本附件清单后缀
     */
    protected static final String UPLOAD_FILES_SUFFIX = "\n</upload_files>";

    /**
     * 视觉模型直接内嵌支持的图片后缀
     */
    protected static final List<String> VISION_IMAGE_SUFFIXES =
            Arrays.asList(".png", ".jpg", ".jpeg", ".webp", ".bmp");

    /**
     * JSON 序列化器
     */
    protected final ObjectMapper objectMapper;
    /**
     * 临时文件工具（读取图片附件与解析临时文件路径，可为 null）
     */
    protected final TmpFileTools tmpFileTools;
    /**
     * openai 模块属性（视觉图片压缩阈值等配置，可为 null）
     */
    protected final OpenAiOpsProperties properties;

    /**
     * 创建消息转换器
     *
     * @param objectMapper JSON 序列化器，不能为 null
     * @param tmpFileTools 临时文件工具（可为 null）
     * @param properties   openai 模块属性（可为 null）
     * @throws IllegalArgumentException objectMapper 为 null 时抛出
     */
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
     * @throws Exception 附件读取、压缩或序列化失败时抛出
     */
    public HitlMessage toHitlMessage(AiMessageVo item,
                                     AiOperateDto req,
                                     AtomicBoolean hasAttachFiles) throws Exception {
        if (item == null || item.getType() == null || item.getType().isEmpty()) {
            return null;
        }
        String type = item.getType();
        if (HitlMessage.Type.user.equals(type)) {
            UserMessage user = convertUserMessage(item, req, hasAttachFiles);
            if (user == null) {
                return null;
            }
            return HitlMessage.fromAiMessage(user);
        }
        if (HitlMessage.Type.system.equals(type)) {
            SystemMessage system = item.getSystem();
            if (system == null) {
                return null;
            }
            return HitlMessage.fromAiMessage(new SystemMessage(system.getText()));
        }
        if (HitlMessage.Type.assistant.equals(type)) {
            AssistantMessage assistant = convertAssistantMessage(item.getAssistant());
            if (assistant == null) {
                return null;
            }
            return HitlMessage.fromAiMessage(assistant);
        }
        if (HitlMessage.Type.tool.equals(type)) {
            ToolMessage tool = item.getTool();
            if (tool == null) {
                return null;
            }
            ToolMessage ret = new ToolMessage(tool.getId(), tool.getText());
            if (tool.getRequest() != null) {
                ret.setRequest(tool.getRequest().copy());
            }
            return HitlMessage.fromAiMessage(ret);
        }
        return null;
    }

    /**
     * 助手消息规范化：仅复制持久化字段，重新根据工具调用列表确定 finishReason
     */
    protected AssistantMessage convertAssistantMessage(AssistantMessage assistant) {
        if (assistant == null) {
            return null;
        }
        AssistantMessage ret = new AssistantMessage();
        ret.setText(assistant.getText());
        if (assistant.getThinking() != null && !assistant.getThinking().isEmpty()) {
            ret.setThinking(assistant.getThinking());
        }
        List<ToolCallRequest> calls = assistant.getToolCallRequestList();
        if (calls != null && !calls.isEmpty()) {
            List<ToolCallRequest> requestList = new ArrayList<>();
            for (ToolCallRequest call : calls) {
                if (call == null) {
                    continue;
                }
                requestList.add(call.copy());
            }
            if (!requestList.isEmpty()) {
                ret.setToolCallRequestList(requestList);
                ret.setFinishReason(AssistantMessage.FinishReason.TOOL_CALL);
                return ret;
            }
        }
        ret.setFinishReason(AssistantMessage.FinishReason.STOP);
        return ret;
    }

    /**
     * 前端用户消息转换：
     * <ul>
     *     <li>视觉开关开启时：遍历附件生成 filesList，图片压缩后 base64 data-url 写入 UserMessage.files</li>
     *     <li>存在附件时：向用户文本追加 &lt;upload_files&gt; JSON 清单</li>
     * </ul>
     */
    protected UserMessage convertUserMessage(AiMessageVo item,
                                             AiOperateDto req,
                                             AtomicBoolean hasAttachFiles) throws Exception {
        UserMessage user = item.getUser();
        if (user == null) {
            return null;
        }

        String text = user.getText();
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
                    // 文本位于 index 0，图片从 index 1 开始递增
                    int imageIndex = 1;
                    for (Map.Entry<Integer, TmpFileTools.UploadTmpFileMetadata> entry : imageFiles.entrySet()) {
                        Integer index = entry.getKey();
                        TmpFileTools.UploadTmpFileMetadata metadata = entry.getValue();
                        Map<String, Object> map = filesList.get(index);
                        // 将消息的位置添加到附件内容中，为了模型能够对应图片
                        map.put("imageIndex", imageIndex++);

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

                        AiFile aiFile = new AiFile();
                        aiFile.setFileName(metadata.getFileName());
                        aiFile.setSizeInBytes(compressFile.length());
                        aiFile.setUrl(dataUrl);
                        userFiles.add(aiFile);
                    }
                }
            }

            // 追加附件清单到用户消息文本
            String appendText = UPLOAD_FILES_PREFIX
                    + objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(filesList)
                    + UPLOAD_FILES_SUFFIX;
            text = (text == null ? "" : text) + appendText;

            if (hasAttachFiles != null) {
                hasAttachFiles.set(true);
            }
        }

        UserMessage ret = new UserMessage(text);
        if (!userFiles.isEmpty()) {
            ret.setFiles(userFiles);
        }
        return ret;
    }

    /**
     * 提取文件名后缀（小写，含点号），无后缀时返回空串
     */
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

    // ///////////////////////////////////////////////
    // 出参转换：基座模型 -> 前端基座语义结构

    /**
     * 基座工具定义 -> 前端展示用工具定义 DTO
     */
    public AiToolDefinitionDto toToolDefinitionDto(ToolDefinition tool) {
        if (tool == null) {
            return null;
        }
        AiToolDefinitionDto dto = new AiToolDefinitionDto();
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
     * 模型请求载荷 -> 前端展示用基座语义请求结构（调试回显）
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
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", tool.getName());
                item.put("description", tool.getDescription());
                tools.add(item);
            }
        }
        ret.put("tools", tools);
        return ret;
    }

    /**
     * 基座消息转为请求载荷回显用的 Map 结构
     */
    protected Map<String, Object> toMessageMap(AiMessage msg) {
        Map<String, Object> ret = new LinkedHashMap<>();
        if (msg instanceof SystemMessage) {
            SystemMessage system = (SystemMessage) msg;
            ret.put("type", HitlMessage.Type.system);
            ret.put("text", system.getText());
            return ret;
        }
        if (msg instanceof UserMessage) {
            UserMessage user = (UserMessage) msg;
            ret.put("type", HitlMessage.Type.user);
            ret.put("text", user.getText());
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
            ret.put("type", HitlMessage.Type.assistant);
            ret.put("text", assistant.getText());
            if (assistant.getThinking() != null && !assistant.getThinking().isEmpty()) {
                ret.put("thinking", assistant.getThinking());
            }
            if (assistant.getFinishReason() != null) {
                ret.put("finishReason", assistant.getFinishReason().name());
            }
            List<Map<String, Object>> calls = new ArrayList<>();
            if (assistant.getToolCallRequestList() != null) {
                for (ToolCallRequest request : assistant.getToolCallRequestList()) {
                    if (request == null) {
                        continue;
                    }
                    calls.add(toToolCallMap(request));
                }
            }
            if (!calls.isEmpty()) {
                ret.put("toolCallRequestList", calls);
            }
            return ret;
        }
        if (msg instanceof ToolMessage) {
            ToolMessage tool = (ToolMessage) msg;
            ret.put("type", HitlMessage.Type.tool);
            ret.put("id", tool.getId());
            ret.put("text", tool.getText());
            if (tool.getRequest() != null) {
                ret.put("request", toToolCallMap(tool.getRequest()));
            }
            return ret;
        }
        return null;
    }

    /**
     * 工具调用请求转为回显用 Map 结构
     */
    protected Map<String, Object> toToolCallMap(ToolCallRequest request) {
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("id", request.getId());
        call.put("name", request.getName());
        call.put("arguments", request.getArguments());
        return call;
    }

    /**
     * 空文件列表常量（供适配器构建事件）
     */
    public List<TmpFileTools.UploadTmpFileMetadata> emptyAttachFiles() {
        return Collections.emptyList();
    }

    /**
     * 构建消息 VO（工具/系统事件载体）
     */
    public AiMessageVo buildMessageVo(String type) {
        AiMessageVo vo = new AiMessageVo();
        vo.setType(type);
        return vo;
    }

    /**
     * 按事件类型构建系统提示类事件消息载体（type 与对应 SystemMessage 负载字段一并填充）
     * <p>
     * 支持：{@code echo_system_inject}、{@code echo_skill}、{@code echo_dynamic_tool}、
     * {@code echo_truth_prompt}、{@code echo_truth_content}、{@code echo_truth_sync}、
     * {@code echo_loop_engineering}。
     */
    public static AiMessageVo buildSystemEventVo(String eventType, SystemMessage system) {
        AiMessageVo vo = new AiMessageVo();
        vo.setType(eventType);
        if (AgentEventTypes.ECHO_SYSTEM_INJECT.equals(eventType)) {
            vo.setEcho_system_inject(system);
        } else if (AgentEventTypes.ECHO_SKILL.equals(eventType) || HitlAgentEventType.ECHO_SKILL.equals(eventType)) {
            vo.setEcho_skill(system);
        } else if (AgentEventTypes.ECHO_DYNAMIC_TOOL.equals(eventType) || HitlAgentEventType.ECHO_DYNAMIC_TOOL.equals(eventType)) {
            vo.setEcho_dynamic_tool(system);
        } else if (AgentEventTypes.ECHO_TRUTH_CONTENT.equals(eventType)) {
            vo.setEcho_truth_content(system);
        } else if (AgentEventTypes.ECHO_LOOP_ENGINEERING.equals(eventType)) {
            vo.setEcho_loop_engineering(system);
        } else if (AgentEventTypes.ECHO_TRUTH_PROMPT.equals(eventType)) {
            vo.setEcho_truth_prompt(system);
        } else if (AgentEventTypes.ECHO_TRUTH_SYNC.equals(eventType)) {
            vo.setEcho_truth_sync(system);
        }
        return vo;
    }

    /**
     * 提取系统提示类事件消息载体中的 SystemMessage 负载
     */
    public static SystemMessage extractSystemEventMessage(AiMessageVo vo) {
        if (vo == null) {
            return null;
        }
        if (vo.getEcho_truth_prompt() != null) {
            return vo.getEcho_truth_prompt();
        }
        if (vo.getEcho_loop_engineering() != null) {
            return vo.getEcho_loop_engineering();
        }
        if (vo.getEcho_truth_content() != null) {
            return vo.getEcho_truth_content();
        }
        if (vo.getEcho_system_inject() != null) {
            return vo.getEcho_system_inject();
        }
        if (vo.getEcho_skill() != null) {
            return vo.getEcho_skill();
        }
        if (vo.getEcho_dynamic_tool() != null) {
            return vo.getEcho_dynamic_tool();
        }
        if (vo.getEcho_truth_sync() != null) {
            return vo.getEcho_truth_sync();
        }
        return null;
    }

    /**
     * 构建系统消息负载
     */
    public SystemMessage buildSystemMessage(String content) {
        return new SystemMessage(content);
    }

    /**
     * 空 map 常量（供 usage 等使用）
     */
    public Map<String, Object> emptyMap() {
        return new HashMap<>();
    }
}
