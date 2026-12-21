package i2f.ai.std.tools;

import i2f.ai.std.mcp.server.McpServerExpose;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.annotations.Tool;
import i2f.ai.std.tool.annotations.ToolParam;
import i2f.ai.std.tool.annotations.Tools;
import i2f.ai.std.tool.intent.ToolIntent;
import i2f.ai.std.tool.intent.ToolIntentItem;
import i2f.os.WindowsOsUtil;
import i2f.os.data.CommandResult;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.File;
import java.util.concurrent.TimeUnit;

/**
 * @author Ice2Faith
 * @date 2026/9/10 19:57
 * @desc
 */
@McpServerExpose
@ToolIntent(items = @ToolIntentItem(value = CommandTools.TOOL_INTENT_VALUE, description = CommandTools.TOOL_INTENT_DESCRIPTION))
@Data
@NoArgsConstructor
@Tools(tags = {
        "powershell"
})
public class PowershellTools {

    public PowershellTools(LocalFileTools localFileTools) {
        this.localFileTools = localFileTools;
    }

    private LocalFileTools localFileTools;

    @Tool(
            tags = {
                    AiTags.EXECUTABLE_VALUE,
                    AiTags.HUMAN_VALUE,
                    AiTags.COMMAND_VALUE
            }, description = "run an powershell command line."
    )
    public CommandResult run_powershell_command(@ToolParam(value = "command", description = "the powershell command, for example \"Get-Process | Select-Object -First 5\"")
                                                String command,
                                                @ToolParam(value = "workdir", description = "command workdir, cloud be null, means default user dir, for example 'user' or '/home' ")
                                                String workdir) {
        File dir = null;
        if (workdir == null || workdir.isEmpty()) {
            workdir = ".";
        }
        if (localFileTools == null) {
            throw new IllegalStateException("missing local-file secure control.");
        }
        dir = localFileTools.getFile(workdir);
        CommandResult ret = WindowsOsUtil.execPowershell(true, TimeUnit.MINUTES.toMillis(3),
                command, null, dir, null);
        return ret;
    }

    @Tool(
            tags = {
                    AiTags.EXECUTABLE_VALUE,
                    AiTags.HUMAN_VALUE,
                    AiTags.COMMAND_VALUE
            }, description = "run an powershell script, command will run as a temp ps1 script."
    )
    public CommandResult run_powershell_script(@ToolParam(value = "script", description = "the powershell full script content, for example \"Get-Process | Select-Object -First 5\"")
                                               String script,
                                               @ToolParam(value = "workdir", description = "command workdir, cloud be null, means default user dir, for example 'user' or '/home' ")
                                               String workdir) {
        File dir = null;
        if (workdir == null || workdir.isEmpty()) {
            workdir = ".";
        }
        if (localFileTools == null) {
            throw new IllegalStateException("missing local-file secure control.");
        }
        dir = localFileTools.getFile(workdir);
        CommandResult ret = WindowsOsUtil.execPowershellScript(true, TimeUnit.MINUTES.toMillis(3),
                script, null, dir, null);
        return ret;
    }
}
