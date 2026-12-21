package i2f.springboot.ops.ai.tools;

import i2f.ai.std.mcp.server.McpServerExpose;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.annotations.Tool;
import i2f.ai.std.tool.annotations.ToolParam;
import i2f.ai.std.tool.annotations.Tools;
import i2f.ai.std.tool.intent.ToolIntent;
import i2f.ai.std.tool.intent.ToolIntentItem;
import i2f.ai.std.tools.LocalFileTools;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/12/21 18:28
 * @desc
 */
@McpServerExpose(false)
@ToolIntent(items = @ToolIntentItem(value = "tmp_file", description = "提供针对上传的临时文件的读写能力"))
@ConditionalOnExpression("${ai.tools.tmp-file.enable:true}")
@Data
@NoArgsConstructor
@Component
@Tools(tags = {
        AiTags.FILE_VALUE
})
public class ShowFileTools {
    @Autowired(required = false)
    private LocalFileTools localFileTools;

    @Autowired(required = false)
    private TmpFileTools tmpFileTools;

    @Tool(
            tags = {
                    AiTags.READONLY_VALUE
            },
            description = "show local file to user ui that cloud be view or save.\n"
                    + LocalFileTools.PATH_PROMPT
                    + "\n Also support " + TmpFileTools.PROTOCOL + "://xxx url."
    )
    public TmpFileTools.FileAttachMessage show_file_to_user(
            @ToolParam(value = "filePathList", description = "file path list, e.g. [\"/test.txt\"] or [\"/user/User.java\"]")
            List<String> filePathList) throws Exception {
        TmpFileTools.FileAttachMessage ret = new TmpFileTools.FileAttachMessage();
        ret.setSendToLlm(false);
        ret.setFiles(new ArrayList<>());

        if (filePathList != null) {
            for (String filePath : filePathList) {
                if (filePath == null) {
                    continue;
                }
                filePath = filePath.trim();
                TmpFileTools.UploadTmpFileMetadata metadata = tmpFileTools.getFileMetadataByUrl(filePath);
                if (metadata == null) {
                    File file = localFileTools.getFile(filePath);
                    metadata = tmpFileTools.linkFile(file);
                }
                if (metadata != null) {
                    ret.getFiles().add(metadata);
                }
            }
        }

        if (!ret.getFiles().isEmpty()) {
            ret.setContent(ret.getFiles().size() + " file(s) has show to user.");
        } else {
            ret.setContent("not found any file cloud shou to user.");
        }
        return ret;
    }
}
