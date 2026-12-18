package i2f.springboot.ops.openai.tool.impl;

import i2f.ai.std.mcp.server.McpServerExpose;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolCallContextHolder;
import i2f.ai.std.tool.annotations.Tool;
import i2f.ai.std.tool.annotations.ToolParam;
import i2f.ai.std.tool.annotations.Tools;
import i2f.ai.std.tool.intent.ToolIntent;
import i2f.ai.std.tool.intent.ToolIntentItem;
import i2f.io.file.FileUtil;
import i2f.io.stream.StreamUtil;
import i2f.springboot.ops.agent.data.AiOperateDto;
import i2f.springboot.ops.openai.data.OpenAiOperateDto;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.io.*;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * @author Ice2Faith
 * @date 2026/6/2 11:34
 * @desc
 */
@McpServerExpose
@ToolIntent(items = @ToolIntentItem(value = "file", description = "提供本地文件系统的操作能力"))
@ConditionalOnExpression("${ai.tools.file.enable:true}")
@Data
@NoArgsConstructor
@Component
@Tools(tags = {
        AiTags.FILE_VALUE
})
public class LocalFileTools {
    public static final DateTimeFormatter BACKUP_TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    public static final String ABS_PATH_PREFIX = ":::abs:";
    public static final String PATH_PROMPT = "All paths are workspace-relative. \"/foo\" => \"<workspace>/foo\".\n" +
            "Use `" + ABS_PATH_PREFIX + "` prefix for real absolute paths, e.g. `" + ABS_PATH_PREFIX + "/real/abs/path`.\n" +
            "External access may be denied unless allowed by policy.";

    @Value("${ai.tools.file.root-path:./ai-root}")
    protected String rootPath = "./ai-root";

    @Value("${ai.tools.file.backup-file:true}")
    protected boolean backupFile = true;

    @Value("${ai.tools.file.allow-change-full-access:false}")
    protected boolean allowChangeFullAccess = false;

    @Value("${ai.tools.file.full-access:false}")
    protected boolean fullAccess = false;


    public boolean currentFullAccess() {
        if (allowChangeFullAccess) {
            Object req = ToolCallContextHolder.get("req");
            if (req instanceof OpenAiOperateDto) {
                OpenAiOperateDto dto = (OpenAiOperateDto) req;
                return dto.isEnableFullAccess();
            }
            if (req instanceof AiOperateDto) {
                AiOperateDto dto = (AiOperateDto) req;
                return dto.isEnableFullAccess();
            }
        }
        return fullAccess;
    }

    @Tool(
            tags = {
                    AiTags.READONLY_VALUE
            },
            description = "get workspace real path and file stat info"
    )
    public Map<String, Object> file_workspace() {
        File rootFile = getRootFile();
        return FileToolUtils.getFileStat(rootFile, null);
    }

    @Tool(
            tags = {
                    AiTags.READONLY_VALUE
            },
            description = "search files by ant pattern.\n" + PATH_PROMPT
    )
    public Map<String, Object> file_search(@ToolParam(value = "startPath", description = "start search path, cloud be null means from root, e.g. / or /user")
                                           String startPath,
                                           @ToolParam(value = "pattern", description = "match pattern, ant match style, e.g. /**/*.java or /**/*user*")
                                           String pattern,
                                           @ToolParam(value = "maxDeep", description = "max search deep, -1 means unlimited, e.g. 3 or 10")
                                           int maxDeep) {
        Map<String, Object> ret = new HashMap<>();

        File startFile = getFile(startPath);
        startFile = FileToolUtils.normalizeFile(startFile);

        List<Map<String, Object>> list = FileToolUtils.searchFiles(startFile, pattern, maxDeep, startFile);
        if (currentFullAccess()) {
            for (Map<String, Object> map : list) {
                try {
                    String file = (String) map.get("file");
                    map.put("fullPath", FileToolUtils.normalizeFile(new File(startFile, file)));
                } catch (Throwable e) {
                    // ignore
                }
            }
        }

        ret.put("realStartPath", startFile.getAbsolutePath());
        ret.put("results", list);

        return ret;
    }

    @Tool(
            tags = {
                    AiTags.READONLY_VALUE
            },
            description = "list files in path.\n" + PATH_PROMPT
    )
    public Map<String, Object> file_list(@ToolParam(value = "path", description = "list path, cloud be null means from root, e.g. / or /user")
                                         String path,
                                         @ToolParam(value = "regex", description = "match regex, java regex style(support '(?i)' prefix ignore case), cloud be null or empty means returns all, rule is `Matcher.find()`")
                                         String regex) {
        File file = getFile(path);
        Map<String, Object> ret = new HashMap<>();
        ret.put("path", FileToolUtils.getFileStat(file, getRootFile()));

        List<Map<String, Object>> results = new ArrayList<>();

        Pattern pattern = null;
        if (regex != null && !regex.isEmpty()) {
            pattern = Pattern.compile(regex);
        }
        if (file.isDirectory()) {
            File[] files = file.listFiles();
            if (files != null) {
                for (File item : files) {
                    if (pattern == null || pattern.matcher(item.getName()).find()) {
                        results.add(FileToolUtils.getFileStat(item, getRootFile()));
                    }
                }
            }
        }

        ret.put("results", results);

        return ret;
    }

    @Tool(
            tags = {
                    AiTags.WRITABLE_VALUE
            },
            description = "make directory.\n" + PATH_PROMPT
    )
    public boolean file_mkdirs(@ToolParam(value = "path", description = "create path, support multiply path(s), e.g. /user or /user/a/b ")
                               String path) {
        File file = getFile(path);
        if (!file.exists()) {
            file.mkdirs();
        }
        return true;
    }

    @Tool(
            tags = {
                    AiTags.WRITABLE_VALUE
            },
            description = "move file or directory.\n" + PATH_PROMPT
    )
    public boolean file_move(@ToolParam(value = "srcPath", description = "source path, e.g. /user or /user/a/b ")
                             String srcPath,
                             @ToolParam(value = "dstPath", description = "target path, e.g. /user or /user/a/b ")
                             String dstPath) throws IOException {
        File srcFile = getFile(srcPath);
        File dstFile = getFile(dstPath);
        FileUtil.move(dstFile, srcFile);
        return true;
    }

    @Tool(
            tags = {
                    AiTags.WRITABLE_VALUE
            },
            description = "copy file or directory.\n" + PATH_PROMPT
    )
    public boolean file_copy(@ToolParam(value = "srcPath", description = "source path, e.g. /user or /user/a/b ")
                             String srcPath,
                             @ToolParam(value = "dstPath", description = "target path, e.g. /user or /user/a/b ")
                             String dstPath) throws IOException {
        File srcFile = getFile(srcPath);
        File dstFile = getFile(dstPath);
        FileUtil.copy(dstFile, srcFile);
        return true;
    }


    @Tool(
            tags = {
                    AiTags.READONLY_VALUE
            },
            description = "get file statistics, include exists,length,type(dir/file).\n" + PATH_PROMPT
    )
    public Map<String, Object> file_stat(@ToolParam(value = "path", description = "the path, e.g. /user or /user/a.txt ")
                                         String path) {
        File file = getFile(path);
        return FileToolUtils.getFileStat(file, getRootFile());
    }

    @Tool(
            tags = {
                    AiTags.READONLY_VALUE
            },
            description = "get text file total lines.\n" + PATH_PROMPT
    )
    public Map<String, Object> file_total_lines(@ToolParam(value = "path", description = "the path, e.g. /user or /user/a.txt ")
                                                String path) throws Exception {
        File file = getFile(path);
        return FileToolUtils.getFileTotalLines(file, getRootFile());
    }

    @Tool(
            tags = {
                    AiTags.READONLY_VALUE
            },
            description = "Reads text file content by line range [startLine, endLine). Note: Inclusive startLine, exclusive endLine." +
                    "Return field `textContent` format is `<line_number> | <text_content>` of every line." +
                    "CRITICAL: The `<line_number> |` prefix is for visual positioning only. " +
                    "When extracting text for editing, you MUST strictly preserve ALL original whitespace and indentation immediately following the `|` separator.\n" + PATH_PROMPT
    )
    public Map<String, Object> file_read_range(@ToolParam(value = "filePath", description = "file path, e.g. / or /user")
                                               String filePath,
                                               @ToolParam(value = "startLine", description = "start line number, value in [1,...], e.g. 1 or 100")
                                               int startLine,
                                               @ToolParam(value = "endLine", description = "end line number, value in [1,...], e.g. 1 or 100")
                                               int endLine
    ) throws IOException {
        File file = getFile(filePath);
        return FileToolUtils.readTextFileRange(file, startLine, endLine);
    }


    @Tool(
            tags = {
                    AiTags.READONLY_VALUE
            },
            description = "search keyword by regex in file, response line range in [1,...].\n" + PATH_PROMPT
    )
    public List<Map<String, Object>> file_regex_search(
            @ToolParam(value = "filePath", description = "file path, e.g. /test.txt or /user/User.java")
            String filePath,
            @ToolParam(value = "pattern", description = "the regex pattern, java standard.")
            String pattern) throws Exception {
        File saveFile = getFile(filePath);
        return FileToolUtils.regexSearchTextFile(saveFile, pattern);
    }

    @Tool(
            tags = {
                    AiTags.WRITABLE_VALUE
            },
            description = "replace file lines in range [startLine,endLine) with new content. Note: Inclusive startLine, exclusive endLine.\n" + PATH_PROMPT
    )
    public Map<String, Object> file_replace_lines(@ToolParam(value = "filePath", description = "file path, e.g. / or /user")
                                                  String filePath,
                                                  @ToolParam(value = "startLine", description = "start line number, value in [1,...], e.g. 1 or 100")
                                                  int startLine,
                                                  @ToolParam(value = "endLine", description = "end line number, value in [1,...], e.g. 1 or 100")
                                                  int endLine,
                                                  @ToolParam(value = "content", description = "new content to replace, cloud be multi-line string, cloud be null means delete this line")
                                                  String content) throws IOException {
        File file = getFile(filePath);
        // 如果开启了备份，那就一定要先备份
        if (backupFile) {
            backupFile(file);
        }

        // 读取所有行
        List<String> lines = new ArrayList<>();
        String text = StreamUtil.readString(file);
        lines.addAll(Arrays.asList(text.split("\n")));

        int totalLines = lines.size();
        int realizeStartLine = Math.max(1, startLine);
        int realizeEndLine = Math.min(endLine, totalLines + 1);

        List<String> prefixLines = new ArrayList<>();
        List<String> suffixLines = new ArrayList<>();

        for (int i = 1; i < totalLines + 1; i++) {
            if (i >= realizeStartLine && i < realizeEndLine) {
                continue;
            }
            if (i < realizeStartLine) {
                prefixLines.add(lines.get(i - 1));
            } else if (i >= realizeEndLine) {
                suffixLines.add(lines.get(i - 1));
            }
        }

        int newLineCount = 0;
        List<String> saveLines = new ArrayList<>();
        saveLines.addAll(prefixLines);
        if (content != null) {
            String[] contentLines = content.split("\n");
            newLineCount = contentLines.length;
            saveLines.addAll(Arrays.asList(contentLines));
        }
        saveLines.addAll(suffixLines);

        String writeText = String.join("\n", saveLines);
        StreamUtil.writeString(writeText, file);

        // 返回结果
        Map<String, Object> ret = new HashMap<>();
        ret.put("realizeStartLine", realizeStartLine);
        ret.put("realizeEndLine", realizeEndLine);
        ret.put("replacedLineCount", Math.max(0, realizeEndLine - realizeStartLine));
        ret.put("newLineCount", newLineCount);
        ret.put("totalLinesAfter", saveLines.size());
        return ret;
    }

    @Tool(
            tags = {
                    AiTags.WRITABLE_VALUE
            },
            description = "write text content to file, if the path not exists will auto created.\n" + PATH_PROMPT
    )
    public boolean file_write(
            @ToolParam(value = "filePath", description = "file path, e.g. /test.txt or /user/User.java")
            String filePath,
            @ToolParam(value = "content", description = "the text content")
            String content,
            @ToolParam(value = "append", description = "append mode if is true, cloud be null means cover or create new")
            Boolean append
    ) throws Exception {
        File saveFile = getFile(filePath);
        // 如果开启了备份，那就一定要先备份
        if (backupFile) {
            backupFile(saveFile);
        }
        File dir = saveFile.getParentFile();
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }
        try (FileWriter writer = new FileWriter(saveFile, append != null && append)) {
            writer.write(content);
            return true;
        }
    }

    @Tool(
            tags = {
                    AiTags.WRITABLE_VALUE
            },
            description = "replace keyword by regex in file, use String.replaceAll(...) implements, response line range in [1,...].\n" + PATH_PROMPT
    )
    public boolean file_regex_replace(
            @ToolParam(value = "filePath", description = "file path, e.g. /test.txt or /user/User.java")
            String filePath,
            @ToolParam(value = "pattern", description = "the regex pattern, java standard.")
            String pattern,
            @ToolParam(value = "replacement", description = "the replace text, java standard.")
            String replacement) throws Exception {
        File saveFile = getFile(filePath);
        if (backupFile) {
            backupFile(saveFile);
        }


        String content = StreamUtil.readString(saveFile);
        content = content.replaceAll(pattern, replacement);

        StreamUtil.writeString(content, saveFile);

        return true;
    }

    @Tool(
            tags = {
                    AiTags.WRITABLE_VALUE
            },
            description = "delete file or directory(recursive delete all).\n" + PATH_PROMPT
    )
    public boolean file_delete(@ToolParam(value = "path", description = "delete path, e.g. /user or /user/a/b ")
                               String path) throws IOException {
        File file = getFile(path);
        FileUtil.moveToTrash(file);
        return true;
    }

    @Tool(
            tags = {
                    AiTags.READONLY_VALUE
            },
            description = "get file hash.\n" + PATH_PROMPT
    )
    public Map<String, Object> file_hash(@ToolParam(value = "path", description = "delete path, e.g. /user or /user/a/b ")
                                         String path,
                                         @ToolParam(value = "algo", description = "hash algorithm name in JCE, cloud be null means MD5 ")
                                         String algo) throws Exception {
        File file = getFile(path);
        if (algo == null || algo.isEmpty()) {
            algo = "MD5";
        }
        Map<String, Object> ret = new HashMap<>();
        ret.put("file", path);
        ret.put("algo", algo);
        ret.put("exists", file.exists());
        if (file.exists()) {
            ret.put("sizeInBytes", file.length());
            byte[] buff = new byte[1024];
            int len = 0;
            MessageDigest digest = MessageDigest.getInstance(algo);
            try (InputStream is = new FileInputStream(file)) {
                while ((len = is.read(buff)) != -1) {
                    digest.update(buff, 0, len);
                }
            }
            byte[] arr = digest.digest();
            StringBuilder builder = new StringBuilder();
            for (byte bt : arr) {
                builder.append(String.format("%02x", (int) (bt & 0x0ff)));
            }
            String hex = builder.toString();

            ret.put("hexHash", hex);
        }
        return ret;
    }

    public void backupFile(File saveFile) throws IOException {
        File dir = saveFile.getParentFile();
        if (saveFile.exists()) {
            String name = saveFile.getName();
            int idx = name.lastIndexOf(".");
            String suffix = "";
            if (idx >= 0) {
                suffix = name.substring(idx);
                name = name.substring(0, idx);
            }
            dir = new File(dir, ".backup");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File bakFile = new File(dir, name + ".bak" + BACKUP_TIMESTAMP_FORMATTER.format(LocalDateTime.now()) + suffix);
            try (FileInputStream fis = new FileInputStream(saveFile);
                 FileOutputStream fos = new FileOutputStream(bakFile)) {
                StreamUtil.streamCopy(fis, fos, true);
            }
        }
    }

    public File getRootFile() {
        File rootFile = new File(this.rootPath);
        if (!rootFile.exists()) {
            rootFile.mkdirs();
        }
        rootFile = FileToolUtils.normalizeFile(rootFile);
        return rootFile;
    }

    public File getFile(String startPath) {
        File rootFile = getRootFile();
        if (startPath == null || startPath.isEmpty()) {
            startPath = ".";
        }

        if (startPath.startsWith(ABS_PATH_PREFIX)) {
            startPath = startPath.substring(ABS_PATH_PREFIX.length());
            startPath = new File(startPath).getAbsolutePath();
        } else {
            startPath = new File(getRootFile(), startPath).getAbsolutePath();
        }

        if (currentFullAccess()) {
            rootFile = null;
        }

        return FileToolUtils.getSubFile(startPath, rootFile);
    }

    public String getSubPath(File file) {
        return FileToolUtils.getSubPath(file, getRootFile());
    }

}
