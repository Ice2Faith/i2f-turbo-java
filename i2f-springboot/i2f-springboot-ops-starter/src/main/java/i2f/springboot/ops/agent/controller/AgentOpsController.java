package i2f.springboot.ops.agent.controller;

import i2f.ai.rest.openai.metadata.model.HttpOpenAiModelsApi;
import i2f.ai.rest.openai.metadata.model.data.OpenAiModelsItem;
import i2f.ai.rest.openai.metadata.model.data.OpenAiModelsRespDto;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.resp.ApiResp;
import i2f.springboot.ops.agent.data.AgentOperateDto;
import i2f.springboot.ops.agent.service.AgentChatService;
import i2f.springboot.ops.common.*;
import i2f.springboot.ops.home.data.OpsHomeMenuDto;
import i2f.springboot.ops.home.data.OpsHomeMenuGroup;
import i2f.springboot.ops.home.provider.IOpsProvider;
import i2f.springboot.ops.openai.async.AsyncTaskDispatcher;
import i2f.springboot.ops.openai.async.AsyncTaskItem;
import i2f.springboot.ops.openai.controller.OfficeFormatUtil;
import i2f.springboot.ops.openai.data.OpenAiMeta;
import i2f.springboot.ops.openai.tool.impl.TmpFileTools;
import i2f.web.servlet.ServletFileUtil;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.File;
import java.io.InputStream;
import java.io.PrintWriter;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Agent Ops 控制器
 * <p>
 * 提供 Agent 模块的页面、模型、临时文件、工具标签、异步任务、SSE 对话与插话/取消端点，
 * 遵守 ops 加密链路；底层由 {@link AgentChatService} 按每次请求编排 {@code HitlAgent} +
 * {@code HttpOpenAiStreamAiModel} 驱动。
 * <p>
 * 安全说明：
 * <ul>
 *     <li>上传文件摘要校验算法为 SHA-256，字段名 {@code md5} 与前端协议保持一致</li>
 *     <li>上传摘要校验直接复用 {@code MultipartFile.getInputStream()}（不落盘临时文件），
 *     下载/内联由 {@link ServletFileUtil#responseFileAttachment} 统一输出并关闭流</li>
 *     <li>暴露地址/文件地址在使用前做基础合法性校验</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc Agent Ops 控制器
 */
@ConditionalOnExpression("${i2f.springboot.ops.agent.enable:false}")
@Slf4j
@Data
@NoArgsConstructor
@Controller
@RequestMapping(OpsConsts.SPEL_BASE_URL + "/agent")
public class AgentOpsController implements IOpsProvider {

    /**
     * SSE 超时时间（分钟）
     */
    public static final long SSE_TIMEOUT_MINUTES = 5;

    /**
     * 上传校验摘要算法（SHA-256）
     */
    public static final String UPLOAD_DIGEST_ALGORITHM = "SHA-256";

    /**
     * 默认下载文件名
     */
    public static final String DEFAULT_DOWNLOAD_FILE_NAME = "download.data";

    /**
     * 需要转换为 pdf/html 再内联预览的文档后缀
     */
    protected static final List<String> OFFICE_DOC_SUFFIXES = Arrays.asList(
            ".doc", ".dot", ".dotx", ".dotm", ".rtf",
            ".wps", ".wpt", ".odt", ".ott", ".fodt", ".epub"
    );
    protected static final List<String> OFFICE_XLS_SUFFIXES = Arrays.asList(
            ".xls", ".xlsm", ".xlt", ".xltm", ".tsv",
            ".ods", ".ots", ".et", ".ett"
    );
    protected static final List<String> OFFICE_PPT_SUFFIXES = Arrays.asList(
            ".ppt", ".pps", ".dps", ".odp", ".otp", ".ppsx"
    );

    @Autowired
    protected OpsSecureTransfer transfer;

    @Autowired(required = false)
    protected ToolManager toolManager;

    @Autowired(required = false)
    protected TmpFileTools tmpFileTools;

    @Autowired
    protected AsyncTaskDispatcher asyncTaskDispatcher;

    @Autowired
    protected AgentChatService chatService;

    @Override
    public List<OpsHomeMenuDto> getMenus() {
        return Collections.singletonList(new OpsHomeMenuDto()
                .title("Agent")
                .subTitle("基于 HitlAgent 的 Ai 对话工具")
                .icon("el-icon-cpu")
                .href("./agent/index.html")
                .group(OpsHomeMenuGroup.AI)
        );
    }

    @RequestMapping("/")
    public void index(HttpServletRequest request, HttpServletResponse response) throws Exception {
        request.getRequestDispatcher("./index.html").forward(request, response);
    }

    // ///////////////////////////////////////////////
    // 模型列表

    @PostMapping("/models")
    @ResponseBody
    public OpsSecureReturn<OpsSecureDto> models(@RequestBody OpsSecureDto reqDto) throws Exception {
        try {
            AgentOperateDto req = transfer.recv(reqDto, AgentOperateDto.class);
            if (req == null || req.getMeta() == null) {
                throw new IllegalArgumentException("meta must not be null!");
            }
            String baseUrl = requireHttpUrl(req.getMeta().getBaseUrl(), "meta.baseUrl");
            HttpOpenAiModelsApi api = new HttpOpenAiModelsApi();
            api.setBaseUrl(extraStandardBaseUrl(baseUrl));
            api.setApiKey(req.getMeta().getApiKey());
            OpenAiModelsRespDto resp = api.models();
            List<OpenAiModelsItem> data = resp == null ? null : resp.getData();
            if (data == null) {
                throw new IllegalStateException("invalid models response!");
            }
            return transfer.success(data);
        } catch (Throwable e) {
            log.warn("agent models error: " + e.getMessage(), e);
            return transfer.error(e);
        }
    }

    // ///////////////////////////////////////////////
    // 临时文件

    @PostMapping("/tmp-file/upload")
    @ResponseBody
    public OpsSecureReturn<OpsSecureDto> uploadTmpFile(MultipartFile file, OpsSecureDto reqDto,
                                                       HttpServletRequest request) throws Exception {
        try {
            if (tmpFileTools == null) {
                throw new IllegalStateException("manager not enable tmp file upload feature.");
            }
            if (file == null || file.isEmpty()) {
                throw new IllegalArgumentException("upload file must not be empty!");
            }
            AgentOperateDto req = transfer.recv(reqDto, AgentOperateDto.class);
            String expectDigest = req == null ? null : req.getMd5();
            if (expectDigest == null || expectDigest.trim().isEmpty()) {
                throw new IllegalArgumentException("upload file digest must not be empty!");
            }

            // 字段名 md5 与前端协议一致，校验算法为 SHA-256
            String calcDigest = digestSha256(file.getInputStream());
            if (!calcDigest.equalsIgnoreCase(expectDigest.trim())) {
                throw new OpsException("file check sum error");
            }
            TmpFileTools.UploadTmpFileMetadata resp;
            try (InputStream is = file.getInputStream()) {
                resp = tmpFileTools.saveFile(is, resolveUploadFileName(file));
            }
            return transfer.success(resp);
        } catch (Throwable e) {
            log.warn("agent upload tmp file error: " + e.getMessage(), e);
            return transfer.error(e);
        }
    }

    /**
     * 计算输入流的 SHA-256 摘要（小写十六进制），并关闭输入流
     */
    protected String digestSha256(InputStream is) throws Exception {
        MessageDigest digest = MessageDigest.getInstance(UPLOAD_DIGEST_ALGORITHM);
        try (InputStream input = is) {
            byte[] buffer = new byte[8192];
            int len;
            while ((len = input.read(buffer)) > 0) {
                digest.update(buffer, 0, len);
            }
        }
        byte[] bytes = digest.digest();
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte bt : bytes) {
            builder.append(String.format("%02x", bt & 0xff));
        }
        return builder.toString();
    }

    protected String resolveUploadFileName(MultipartFile file) {
        String name = file.getOriginalFilename();
        if (name == null || name.trim().isEmpty()) {
            return DEFAULT_DOWNLOAD_FILE_NAME;
        }
        return name;
    }

    @PostMapping("/tmp-file/download")
    public void downloadTmpFile(@RequestBody OpsSecureDto reqDto,
                                HttpServletRequest request,
                                HttpServletResponse response) throws Exception {
        try {
            if (tmpFileTools == null) {
                throw new IllegalStateException("manager not enable tmp file upload feature.");
            }
            AgentOperateDto req = transfer.recv(reqDto, AgentOperateDto.class);
            String fileUrl = req == null ? null : req.getFileUrl();
            File file = tmpFileTools.getFileByUrl(fileUrl);
            boolean parsedText = req != null && req.isParsedText();
            if (parsedText) {
                file = tmpFileTools.parseAsTextFile(file);
            }
            String realName = resolveRealFileName(tmpFileTools, fileUrl, file);
            if (parsedText) {
                realName = realName + ".parsed.txt";
            }
            ServletFileUtil.responseFileAttachment(file, realName, null, true, response);
        } catch (Throwable e) {
            log.warn("agent download tmp file error: " + e.getMessage(), e);
            writeInternalServerError(response);
        }
    }

    @GetMapping("/tmp-file/inline")
    public void inlineTmpFile(@RequestParam("fileUrl") String fileUrl,
                              HttpServletRequest request,
                              HttpServletResponse response) throws Exception {
        try {
            if (tmpFileTools == null) {
                throw new IllegalStateException("manager not enable tmp file upload feature.");
            }
            File file = tmpFileTools.getFileByUrl(fileUrl);
            String realName = resolveRealFileName(tmpFileTools, fileUrl, file);
            if (needOfficeConvert(realName)) {
                ApiResp<File> outputResp = OfficeFormatUtil.convertOfficeFile(file, false);
                if (outputResp != null && outputResp.isSuccess() && outputResp.getData() != null) {
                    file = outputResp.getData();
                    realName = file.getName();
                }
            }
            ServletFileUtil.responseFileAttachment(file, realName, null, false, response);
        } catch (Throwable e) {
            log.warn("agent inline tmp file error: " + e.getMessage(), e);
            writeInternalServerError(response);
        }
    }

    protected String resolveRealFileName(TmpFileTools tools, String fileUrl, File file) {
        String realName = null;
        if (tools != null && fileUrl != null && !fileUrl.isEmpty()) {
            TmpFileTools.UploadTmpFileMetadata metadata = tools.getFileMetadataByUrl(fileUrl);
            if (metadata != null) {
                realName = metadata.getFileName();
            }
        }
        if (realName == null || realName.isEmpty()) {
            realName = file == null ? null : file.getName();
        }
        if (realName == null || realName.isEmpty()) {
            realName = DEFAULT_DOWNLOAD_FILE_NAME;
        }
        return realName;
    }

    protected boolean needOfficeConvert(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return false;
        }
        int idx = fileName.lastIndexOf(".");
        if (idx < 0) {
            return false;
        }
        String suffix = fileName.substring(idx).toLowerCase();
        return OFFICE_DOC_SUFFIXES.contains(suffix)
                || OFFICE_XLS_SUFFIXES.contains(suffix)
                || OFFICE_PPT_SUFFIXES.contains(suffix);
    }

    protected void writeInternalServerError(HttpServletResponse response) {
        try {
            response.setStatus(HttpStatus.INTERNAL_SERVER_ERROR.value());
            PrintWriter writer = response.getWriter();
            writer.write("Internal Server Error");
            writer.flush();
        } catch (Throwable e) {
            log.debug("write error response failed: " + e.getMessage(), e);
        }
    }

    // ///////////////////////////////////////////////
    // 工具标签与异步任务

    @PostMapping("/tool/tags")
    @ResponseBody
    public OpsSecureReturn<OpsSecureDto> toolTags(@RequestBody OpsSecureDto reqDto) throws Exception {
        try {
            transfer.recv(reqDto, AgentOperateDto.class);
            Set<String> tags = new TreeSet<>();
            if (toolManager != null) {
                List<ToolDefinition> tools = toolManager.listTools();
                if (tools != null) {
                    for (ToolDefinition tool : tools) {
                        if (tool == null) {
                            continue;
                        }
                        Set<String> next = tool.getTags();
                        if (next != null) {
                            tags.addAll(next);
                        }
                    }
                }
            }
            return transfer.success(tags);
        } catch (Throwable e) {
            log.warn("agent tool tags error: " + e.getMessage(), e);
            return transfer.error(e);
        }
    }

    @PostMapping("/async/task/query")
    @ResponseBody
    public OpsSecureReturn<OpsSecureDto> queryAsyncTask(@RequestBody OpsSecureDto reqDto) throws Exception {
        try {
            AgentOperateDto req = transfer.recv(reqDto, AgentOperateDto.class);
            List<AsyncTaskItem> asyncTasks = req == null ? null : req.getAsyncTasks();
            if (asyncTasks == null) {
                return transfer.success(Collections.emptyList());
            }
            OpenAiMeta openAiMeta = null;
            if (req.getMeta() != null) {
                openAiMeta = new OpenAiMeta();
                openAiMeta.setBaseUrl(req.getMeta().getBaseUrl());
                openAiMeta.setApiKey(req.getMeta().getApiKey());
            }
            List<AsyncTaskItem> result = new ArrayList<>(asyncTasks.size());
            for (AsyncTaskItem item : asyncTasks) {
                result.add(asyncTaskDispatcher.query(item, openAiMeta));
            }
            return transfer.success(result);
        } catch (Throwable e) {
            log.warn("agent async task query error: " + e.getMessage(), e);
            return transfer.error(e);
        }
    }

    // ///////////////////////////////////////////////
    // 对话流、插话、取消

    @PostMapping("/stream")
    public SseEmitter stream(@RequestBody OpsSecureDto reqDto,
                             HttpServletRequest request) throws Exception {
        SseEmitter emitter = new SseEmitter(TimeUnit.MINUTES.toMillis(SSE_TIMEOUT_MINUTES));
        chatService.stream(reqDto, request, emitter);
        return emitter;
    }

    @PostMapping("/interject")
    @ResponseBody
    public OpsSecureReturn<OpsSecureDto> interject(@RequestBody OpsSecureDto reqDto) throws Exception {
        try {
            AgentOperateDto req = transfer.recv(reqDto, AgentOperateDto.class);
            Map<String, Object> result = chatService.interject(req);
            return transfer.success(result);
        } catch (Throwable e) {
            log.warn("agent interject error: " + e.getMessage(), e);
            return transfer.error(e);
        }
    }

    @PostMapping("/cancel")
    @ResponseBody
    public OpsSecureReturn<OpsSecureDto> cancel(@RequestBody OpsSecureDto reqDto) throws Exception {
        try {
            AgentOperateDto req = transfer.recv(reqDto, AgentOperateDto.class);
            boolean cancelled = chatService.cancel(req == null ? null : req.getSessionId());
            return transfer.success(cancelled);
        } catch (Throwable e) {
            log.warn("agent cancel error: " + e.getMessage(), e);
            return transfer.error(e);
        }
    }

    // ///////////////////////////////////////////////
    // 通用工具

    public String extraStandardBaseUrl(String url) {
        if (url == null) {
            return null;
        }
        String ret = url.trim();
        while (ret.endsWith("/")) {
            ret = ret.substring(0, ret.length() - 1);
        }
        return ret;
    }

    protected String requireHttpUrl(String url, String fieldName) {
        if (url == null || url.trim().isEmpty()) {
            throw new IllegalArgumentException(fieldName + " must not be blank!");
        }
        String trimmed = url.trim();
        String lower = trimmed.toLowerCase();
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw new IllegalArgumentException(fieldName + " must start with http:// or https://!");
        }
        return trimmed;
    }
}
