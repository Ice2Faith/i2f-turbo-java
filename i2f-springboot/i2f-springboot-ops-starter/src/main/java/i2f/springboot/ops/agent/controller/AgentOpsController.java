package i2f.springboot.ops.agent.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import i2f.springboot.ops.openai.tool.impl.TmpFileTools;
import i2f.web.servlet.ServletFileUtil;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.ResponseExtractor;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Agent Ops 控制器
 * <p>
 * 复刻旧 {@code OpenAiOpsController} 的端点与加密链路，底层改为每请求临时构建
 * {@code HitlAgent} + {@code HttpOpenAiStreamAiModel}（由 {@link AgentChatService} 编排）。
 * <p>
 * 安全说明：
 * <ul>
 *     <li>上传文件校验摘要由旧 MD5 升级为 SHA-256（字段名 {@code md5} 保留兼容旧前端协议）</li>
 *     <li>所有文件流、输入流均使用 try-with-resources 释放</li>
 *     <li>暴露地址/文件地址在使用前做基础合法性校验</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc Agent Ops 控制器
 */
@ConditionalOnExpression("${i2f.springboot.ops.agent.enable:false}")
@ConditionalOnClass(RestTemplate.class)
@Slf4j
@Data
@NoArgsConstructor
@Controller
@RequestMapping(OpsConsts.SPEL_BASE_URL + "/agent")
public class AgentOpsController implements IOpsProvider {

    /**
     * SSE 超时时间（分钟，与旧控制器一致）
     */
    public static final long SSE_TIMEOUT_MINUTES = 5;

    /**
     * 上传校验摘要算法（安全算法，替代旧 MD5）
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

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired(required = false)
    protected ToolManager toolManager;

    @Autowired(required = false)
    protected TmpFileTools tmpFileTools;

    @Autowired
    protected AsyncTaskDispatcher asyncTaskDispatcher;

    @Autowired
    protected AgentChatService chatService;

    protected RestTemplate restTemplate = createRestTemplate();

    protected SecureRandom random = new SecureRandom();

    protected RestTemplate createRestTemplate() {
        return new RestTemplateBuilder()
                .setConnectTimeout(Duration.ofSeconds(30))
                .setReadTimeout(Duration.ofMinutes(5))
                .build();
    }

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
            String url = extraStandardBaseUrl(baseUrl) + "/models";
            String apiKey = req.getMeta().getApiKey();
            String json = restTemplate.execute(url, HttpMethod.GET, request -> {
                if (apiKey != null && !apiKey.isEmpty()) {
                    request.getHeaders().add("Authorization", "Bearer " + apiKey);
                }
                request.getHeaders().add(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
            }, new ResponseExtractor<String>() {
                @Override
                public String extractData(ClientHttpResponse response) throws IOException {
                    StringBuilder builder = new StringBuilder();
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(response.getBody(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            builder.append(line).append("\n");
                        }
                    }
                    return builder.toString();
                }
            });
            if (json == null || json.trim().isEmpty()) {
                throw new IllegalStateException("empty response from models endpoint!");
            }
            Map<String, Object> map = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
            Object data = map == null ? null : map.get("data");
            if (!(data instanceof List)) {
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

            File tmpFile = File.createTempFile("upload-" + UUID.randomUUID().toString().replace("-", ""), ".tmp");
            try {
                String calcDigest = copyAndDigest(file, tmpFile);
                // 字段名 md5 保持旧协议兼容，实际校验算法已升级为 SHA-256
                if (!calcDigest.equalsIgnoreCase(expectDigest.trim())) {
                    throw new OpsException("file check sum error");
                }
                TmpFileTools.UploadTmpFileMetadata resp;
                try (InputStream is = new FileInputStream(tmpFile)) {
                    resp = tmpFileTools.saveFile(is, resolveUploadFileName(file));
                }
                return transfer.success(resp);
            } finally {
                deleteQuietly(tmpFile);
            }
        } catch (Throwable e) {
            log.warn("agent upload tmp file error: " + e.getMessage(), e);
            return transfer.error(e);
        }
    }

    /**
     * 拷贝上传内容到临时文件并计算 SHA-256 摘要（小写十六进制）
     */
    protected String copyAndDigest(MultipartFile file, File tmpFile) throws Exception {
        MessageDigest digest = MessageDigest.getInstance(UPLOAD_DIGEST_ALGORITHM);
        try (InputStream is = file.getInputStream();
             OutputStream os = new FileOutputStream(tmpFile)) {
            byte[] buffer = new byte[8192];
            int len;
            while ((len = is.read(buffer)) > 0) {
                digest.update(buffer, 0, len);
                os.write(buffer, 0, len);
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
        FileInputStream is = null;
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
            is = new FileInputStream(file);
            ServletFileUtil.responseAsFileAttachment(is, true, realName, null, true, response);
        } catch (Throwable e) {
            log.warn("agent download tmp file error: " + e.getMessage(), e);
            writeInternalServerError(response);
        } finally {
            closeQuietly(is);
        }
    }

    @GetMapping("/tmp-file/inline")
    public void inlineTmpFile(@RequestParam("fileUrl") String fileUrl,
                              HttpServletRequest request,
                              HttpServletResponse response) throws Exception {
        FileInputStream is = null;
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
            is = new FileInputStream(file);
            ServletFileUtil.responseAsFileAttachment(is, true, realName, null, false, response);
        } catch (Throwable e) {
            log.warn("agent inline tmp file error: " + e.getMessage(), e);
            writeInternalServerError(response);
        } finally {
            closeQuietly(is);
        }
    }

    protected String resolveRealFileName(TmpFileTools tools, String fileUrl, File file) {
        String realName = null;
        try {
            realName = tools.getRealFileNameByUrl(fileUrl);
        } catch (Throwable e) {
            // ignore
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
            List<AsyncTaskItem> result = new ArrayList<>(asyncTasks.size());
            for (AsyncTaskItem item : asyncTasks) {
                result.add(asyncTaskDispatcher.query(item, req.getMeta()));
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

    protected void deleteQuietly(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        try {
            if (!file.delete()) {
                log.debug("delete tmp file failed: " + file.getAbsolutePath());
            }
        } catch (Throwable e) {
            log.debug("delete tmp file error: " + e.getMessage(), e);
        }
    }

    protected void closeQuietly(InputStream is) {
        if (is == null) {
            return;
        }
        try {
            is.close();
        } catch (Throwable e) {
            log.debug("close stream error: " + e.getMessage(), e);
        }
    }
}
