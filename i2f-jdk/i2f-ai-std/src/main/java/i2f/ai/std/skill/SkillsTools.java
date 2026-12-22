package i2f.ai.std.skill;

import i2f.ai.std.mcp.server.McpServerExpose;
import i2f.ai.std.rag.RagEmbeddingCache;
import i2f.ai.std.rag.RagEmbeddingRecommendUtils;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.annotations.Tool;
import i2f.ai.std.tool.annotations.ToolParam;
import i2f.ai.std.tool.annotations.Tools;
import i2f.context.std.IContext;
import i2f.io.stream.StreamUtil;
import i2f.os.OsUtil;
import i2f.os.data.CommandResult;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.File;
import java.net.URL;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author Ice2Faith
 * @date 2026/3/23 14:11
 * @desc
 */
@McpServerExpose
@Data
@NoArgsConstructor
@Tools(tags = {
        AiTags.SKILL_VALUE
})
public class SkillsTools {
    public static final String SKILL_SEARCH = "skill_search";
    public static final String GET_SKILL_DOCUMENT = "get_skill_document";
    public static final String GET_SKILL_RESOURCE = "get_skill_resource";
    public static final String RUN_SKILL_SCRIPT = "run_skill_script";

    protected volatile IContext context;
    protected volatile Supplier<Map<String, SkillDefinition>> skillDefinitionSupplier;

    /**
     * 用于相似检索，如果传入，将尝试使用相似检索，否则该功能不启用
     */
    private RagWorker ragWorker;
    private RagEmbeddingCache embeddingCache = RagEmbeddingCache.sharedEmbeddingCache();

    @Data
    @NoArgsConstructor
    public static class CategoryItem {
        protected String name;
        protected String description;
    }

    public List<SkillDefinition> getSkillDefinitions() {
        List<SkillDefinition> ret = new ArrayList<>();
        if (skillDefinitionSupplier != null) {
            ret.addAll(skillDefinitionSupplier.get().values());
        }
        return ret;
    }

    @Tool(value = SKILL_SEARCH,
            tags = {
                    AiTags.AUTO_VALUE,
                    AiTags.READONLY_VALUE,
            },
            description = "检索技能(skill)通过名称或描述")
    public Map<String, Object> skill_search(@ToolParam(value = "regex", description = "the search regex(java style, allow prefix, such `(?i) to ignore case`, implements by `Matcher.find()`), cloud be null or empty means got all, for example: `(?i)pandoc|markitdown`")
                                            String regex,
                                            @ToolParam(value = "query", description = "the similar query for search , use similar query if current support")
                                            String query) throws Exception {
        List<SkillDefinition> definitions = getSkillDefinitions();
        Map<String, Object> ret = new HashMap<>();

        Set<CategoryItem> list = new LinkedHashSet<>();
        if (regex == null || regex.isEmpty()) {
            for (SkillDefinition definition : definitions) {
                CategoryItem item = new CategoryItem();
                item.setName(definition.getName());
                item.setDescription(definition.getDescription());
                list.add(item);
            }
        } else {
            Pattern compile = Pattern.compile(regex);
            for (SkillDefinition definition : definitions) {
                Matcher matcher = compile.matcher(definition.getName());
                if (matcher.find()) {
                    CategoryItem item = new CategoryItem();
                    item.setName(definition.getName());
                    item.setDescription(definition.getDescription());
                    list.add(item);
                    continue;
                }

                matcher = compile.matcher(definition.getDescription());
                if (matcher.find()) {
                    CategoryItem item = new CategoryItem();
                    item.setName(definition.getName());
                    item.setDescription(definition.getDescription());
                    list.add(item);
                    continue;
                }
            }
        }

        ret.put("similarQueryEnabled", false);
        if (ragWorker != null && ragWorker.getModel() != null) {
            ret.put("similarQueryEnabled", true);
            if (query != null && !query.isEmpty()) {
                List<SkillDefinition> recommendList = RagEmbeddingRecommendUtils.recommendSkills(query, definitions,
                        5,
                        ragWorker.getModel(),
                        embeddingCache
                );
                for (SkillDefinition definition : recommendList) {
                    CategoryItem item = new CategoryItem();
                    item.setName(definition.getName());
                    item.setDescription(definition.getDescription());
                    list.add(item);
                }
            }
        }

        ret.put("skills", list);
        ret.put("summary", "matched " + definitions.size() + ", total " + definitions.size());
        ret.put("hint", "not matched wanted skills, maybe change `pattern` retry, or empty pattern to got all skills.");
        return ret;
    }

    @Tool(value = GET_SKILL_DOCUMENT,
            tags = {
                    AiTags.AUTO_VALUE,
                    AiTags.READONLY_VALUE,
            },
            description = "获取技能(skill)的文档")
    public String get_skill_document(@ToolParam(description = "技能名称，例如：search_website") String skillName) throws Exception {
        if (skillName == null || !skillName.matches("^[a-zA-Z0-9\\-_\\.]+$")) {
            throw new IllegalArgumentException("bad skillName accept");
        }
        URL url = null;
        for (String fileName : SkillsHelper.POSSIBLE_SKILL_FILE_NAME) {
            url = SkillsHelper.getSkillResource("skills/" + skillName + "/" + fileName);
            if (url != null) {
                if ("file".equalsIgnoreCase(url.getProtocol())) {
                    File file = new File(url.toURI());
                    if (file.exists() && file.isFile()) {
                        break;
                    }
                }
            }
        }
        if (url == null) {
            throw new IllegalStateException("skill [" + skillName + "] not found");
        }

        String text = StreamUtil.readString(url);
        return text;
    }

    @Tool(value = GET_SKILL_RESOURCE,
            tags = {
                    AiTags.AUTO_VALUE,
                    AiTags.READONLY_VALUE,
            }, description = "获取技能(skill)中的资源或者脚本")
    public String get_skill_resource(@ToolParam(description = "技能名称，例如：search_website") String skillName,
                                     @ToolParam(description = "资源路径，例如：script/test.py") String resourcePath) throws Exception {
        if (skillName == null || !skillName.matches("^[a-zA-Z0-9\\-_\\.]+$")) {
            throw new IllegalArgumentException("bad skillName accept");
        }
        resourcePath = SkillsHelper.safeSkillResourcePath(resourcePath);

        URL url = SkillsHelper.getSkillResource("skills/" + skillName + "/" + resourcePath);
        if (url == null) {
            throw new IllegalStateException("skill [" + skillName + "] asset [" + resourcePath + "] not found");
        }
        if ("file".equalsIgnoreCase(url.getProtocol())) {
            File file = new File(url.toURI());
            if (!file.exists()) {
                throw new IllegalStateException("skill [" + skillName + "] asset file [" + resourcePath + "] not found");
            }
            if (!file.isFile()) {
                throw new IllegalStateException("skill [" + skillName + "] asset file [" + resourcePath + "] not is file");
            }
        }
        return StreamUtil.readString(url);
    }

    @Tool(value = RUN_SKILL_SCRIPT,
            tags = {
                    AiTags.EXECUTABLE_VALUE,
                    AiTags.HUMAN_VALUE,
                    AiTags.COMMAND_VALUE
            }, description = "执行技能(skill)中的命令行脚本"
    )
    public CommandResult run_skill_script(@ToolParam(description = "技能名称，例如：search_website") String skillName,
                                          @ToolParam(description = "脚本路径，例如：script/test.py") String scriptPath,
                                          @ToolParam(description = "脚本的命令行参数，例如：-o -l test.txt") List<String> commandArguments) throws Exception {
        if (skillName == null || !skillName.matches("^[a-zA-Z0-9\\-_\\.]+$")) {
            throw new IllegalArgumentException("bad skillName accept");
        }
        scriptPath = SkillsHelper.safeSkillResourcePath(scriptPath);

        if (commandArguments == null) {
            commandArguments = new ArrayList<>();
        }

        URL url = SkillsHelper.getSkillResource("skills/" + skillName + "/" + scriptPath);
        if (url == null) {
            throw new IllegalStateException("skill [" + skillName + "] script asset [" + scriptPath + "] not found");
        }
        File scriptFile = new File(url.toURI());
        if (!scriptFile.exists()) {
            throw new IllegalStateException("skill [" + skillName + "] script file [" + scriptPath + "] not found");
        }
        if (!scriptFile.isFile()) {
            throw new IllegalStateException("skill [" + skillName + "] script file [" + scriptPath + "] not is file");
        }
        return runScript(scriptFile, commandArguments);
    }

    public SkillScriptRunner getScriptRunner(String suffix) {
        if (context == null) {
            return null;
        }
        try {
            List<SkillScriptRunner> beans = context.getBeans(SkillScriptRunner.class);
            for (SkillScriptRunner runner : beans) {
                if (Objects.equals(runner.suffix(), suffix)) {
                    return runner;
                }
            }
        } catch (Exception e) {
            // ignore
        }
        return null;
    }

    public CommandResult runScript(File scriptFile, List<String> commandArguments) throws Exception {
        String name = scriptFile.getName();
        String suffix = "";
        int idx = name.lastIndexOf(".");
        if (idx >= 0) {
            suffix = name.substring(idx).toLowerCase();
        }

        SkillScriptRunner runner = getScriptRunner(suffix);
        if (runner != null) {
            return runner.runScript(scriptFile, commandArguments);
        }

        List<String> commandArr = new ArrayList<>();

        if (".py".equals(suffix)) {
            commandArr.add("python");
        } else if (".pl".equals(suffix)) {
            commandArr.add("perl");
        } else if (".js".equals(suffix)) {
            commandArr.add("node");
        } else if (".ps1".equals(suffix)) {
            commandArr.add("powershell.exe");
            commandArr.add("-NoProfile");            // 不加载用户配置文件，可加快启动速度
            commandArr.add("-NonInteractive");       // 非交互模式，适合后台调用
            commandArr.add("-ExecutionPolicy");
            commandArr.add("Bypass"); // 临时绕过执行策略限制
            commandArr.add("-File");
        } else if (OsUtil.isWindows()) {
            commandArr.add("cmd");
            commandArr.add("/c");
        } else {
            commandArr.add("sh");
        }
        commandArr.add(scriptFile.getName());
        commandArr.addAll(commandArguments);


        CommandResult result = OsUtil.execCmdForResult(true, TimeUnit.MINUTES.toSeconds(3),
                commandArr.toArray(new String[0]),
                null,
                new File(scriptFile.getAbsolutePath()).getParentFile(),
                OsUtil.getCmdCharset());
        return result;
    }


}
