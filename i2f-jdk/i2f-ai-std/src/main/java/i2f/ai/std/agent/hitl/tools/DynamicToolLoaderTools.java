package i2f.ai.std.agent.hitl.tools;

import i2f.ai.std.mcp.McpToolProvider;
import i2f.ai.std.mcp.gateway.AbstractMcpToolGatewayManager;
import i2f.ai.std.mcp.impl.ContextAppMcpToolProvider;
import i2f.ai.std.mcp.server.McpServerExpose;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolCallContextHolder;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.annotations.Tool;
import i2f.ai.std.tool.annotations.ToolParam;
import i2f.ai.std.tool.definition.ToolDefinition;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.lang.reflect.Method;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author Ice2Faith
 * @date 2026/7/5 17:27
 * @desc
 */
@McpServerExpose(false)
public class DynamicToolLoaderTools {
    private static final Set<String> exposeTools;

    static {
        Set<String> names = new HashSet<>();
        Method[] methods = DynamicToolLoaderTools.class.getDeclaredMethods();
        for (Method method : methods) {
            Tool ann = method.getAnnotation(Tool.class);
            if (ann == null) {
                continue;
            }
            String name = method.getName();
            String value = ann.value();
            if (value != null && !value.isEmpty()) {
                name = value;
            }
            names.add(name);
        }
        exposeTools = Collections.unmodifiableSet(names);
    }

    public static Set<String> toolNames() {
        return new HashSet<>(exposeTools);
    }

    public static final String NAME_LIST_PROVIDER = "tools_provider_list";
    public static final String NAME_LIST_TOOLS = "list_tools_from_providers";
    public static final String NAME_SEARCH_TOOLS = "search_tools";
    public static final String NAME_LOAD_TOOLS = "load_tools_by_names";

    public static final String SYSTEM_PROMPT = "# 动态工具查找与加载\n" +
            "\n" +
            "- 系统集成多个工具供应商\n" +
            "- 使用 `" + NAME_LIST_PROVIDER + "` 获取所有供应商列表\n" +
            "- 每个供应商提供一组工具\n" +
            "- 使用 `" + NAME_LIST_TOOLS + "` 获取某些供应商都提供了哪些工具\n" +
            "\t- 【重要】只能获取 `" + NAME_LIST_PROVIDER + "` 中支持的供应商\n" +
            "    - 其中 `" + ContextAppMcpToolProvider.DEFAULT_NAME + "` 供应商是特殊的，可能包含系统开发者单独提供的各个领域的工具\n" +
            "    - 当其他供应商没有相关工具时，`" + ContextAppMcpToolProvider.DEFAULT_NAME + "` 可能包含这些工具\n" +
            "- 可以使用 `" + NAME_SEARCH_TOOLS + "` 尝试直接查找可能提供的工具\n" +
            "\t- 【注意】直接找不到时，可以通过供应商列举查看方式逐步探索\n" +
            "- 工具需要被加载才能使用\n" +
            "- 使用 `" + NAME_LOAD_TOOLS + "` 来加载工具\n" +
            "\t- 【重要】只能加载来自 `" + NAME_LIST_TOOLS + "` 或 `" + NAME_SEARCH_TOOLS + "` 中能够提供的工具\n" +
            "- 工具数量有限制，使用LRU策略自动卸载最久未使用的工具\n" +
            "- 因此，需要动态加载工具";
    ;

    private ToolManager toolManager;

    public DynamicToolLoaderTools(ToolManager toolManager) {
        this.toolManager = toolManager;
    }

    public static final String CONTEXT_KEY_LOADED_TOOLS = McpToolProvider.class.getName() + ".loaded_tools";

    public static List<ToolDefinition> getLoadedTools() {
        return ToolCallContextHolder.getOr(CONTEXT_KEY_LOADED_TOOLS, ArrayList::new);
    }

    public static void setLoadedTools(List<ToolDefinition> list) {
        ToolCallContextHolder.put(CONTEXT_KEY_LOADED_TOOLS, list);
    }

    @Data
    @NoArgsConstructor
    public static class NameDescriptionItem {
        protected String name;
        protected String description;
    }

    @Tool(value = NAME_LIST_PROVIDER,
            tags = {
                    AiTags.AUTO_VALUE,
                    AiTags.READONLY_VALUE
            },
            description = "list all tool provider names"
    )
    public Map<String, Object> tools_provider_list() {
        Map<String, Object> ret = new HashMap<>();
        List<NameDescriptionItem> items = new ArrayList<>();

        if (toolManager instanceof AbstractMcpToolGatewayManager) {
            AbstractMcpToolGatewayManager manager = (AbstractMcpToolGatewayManager) toolManager;
            List<McpToolProvider> mcpProviders = manager.getMcpProviders();

            for (McpToolProvider provider : mcpProviders) {
                NameDescriptionItem item = new NameDescriptionItem();
                item.setName(provider.getName());
                item.setDescription(provider.getDescription());

                items.add(item);
            }
        } else {
            List<ToolDefinition> toolsList = toolManager.listTools();
            Map<String, List<ToolDefinition>> groupedToolsMap = new HashMap<>();
            for (ToolDefinition tool : toolsList) {
                String name = tool.getName();
                String group = ContextAppMcpToolProvider.DEFAULT_NAME;
                int idx = name.indexOf(".");
                if (idx >= 0) {
                    group = name.substring(0, idx);
                }
                if (group.isEmpty()) {
                    group = ContextAppMcpToolProvider.DEFAULT_NAME;
                }
                List<ToolDefinition> list = groupedToolsMap.computeIfAbsent(group, k -> new ArrayList<>());
                list.add(tool);
            }

            for (Map.Entry<String, List<ToolDefinition>> entry : groupedToolsMap.entrySet()) {
                String group = entry.getKey();
                List<ToolDefinition> list = entry.getValue();

                StringBuilder builder = new StringBuilder();
                builder.append("include tools : ");
                for (int i = 0; i < list.size(); i++) {
                    ToolDefinition item = list.get(i);
                    String name = item.getName();
                    if (name.startsWith(group)) {
                        name = name.substring(group.length() + 1);
                    }
                    if (i > 0) {
                        builder.append(", ");
                    }
                    builder.append(name);

                    if (i >= 3) {
                        break;
                    }
                }
                builder.append(", etc.");

                NameDescriptionItem item = new NameDescriptionItem();
                item.setName(group);
                item.setDescription(builder.toString());

                items.add(item);
            }
        }

        ret.put("providers", items);

        return ret;
    }

    @Tool(value = NAME_LIST_TOOLS,
            tags = {
                    AiTags.AUTO_VALUE,
                    AiTags.READONLY_VALUE
            },
            description = "list all tools in tool provider(s)"
    )
    public Map<String, Object> list_tools_from_providers(
            @ToolParam(value = "providerNames", description = "provider name(s), provider name must from `" + NAME_LIST_PROVIDER + "` returns, cloud be null means all providers, for example [\"app_context\"] or [\"file\", \"command\"]")
            List<String> providerNames) {
        Map<String, Object> ret = new HashMap<>();

        if (providerNames == null) {
            providerNames = new ArrayList<>();
        }
        List<ToolDefinition> tools = new ArrayList<>();

        if (toolManager instanceof AbstractMcpToolGatewayManager) {
            AbstractMcpToolGatewayManager manager = (AbstractMcpToolGatewayManager) toolManager;

            List<McpToolProvider> mcpProviders = manager.getMcpProviders();


            for (McpToolProvider mcpProvider : mcpProviders) {
                String name = mcpProvider.getName();
                if (providerNames.isEmpty() || providerNames.contains(name)) {
                    tools.addAll(manager.getProviderTools(mcpProvider));
                }
            }
        } else {
            Map<String, List<ToolDefinition>> groupedToolsMap = new HashMap<>();
            List<ToolDefinition> toolsList = toolManager.listTools();
            for (ToolDefinition tool : toolsList) {
                String name = tool.getName();
                String group = ContextAppMcpToolProvider.DEFAULT_NAME;
                int idx = name.indexOf(".");
                if (idx >= 0) {
                    group = name.substring(0, idx);
                }
                if (group.isEmpty()) {
                    group = ContextAppMcpToolProvider.DEFAULT_NAME;
                }
                List<ToolDefinition> list = groupedToolsMap.computeIfAbsent(group, k -> new ArrayList<>());
                list.add(tool);
            }

            for (Map.Entry<String, List<ToolDefinition>> entry : groupedToolsMap.entrySet()) {
                String group = entry.getKey();
                if (providerNames.isEmpty() || providerNames.contains(group)) {
                    tools.addAll(entry.getValue());
                }
            }
        }

        List<NameDescriptionItem> items = new ArrayList<>();
        for (ToolDefinition tool : tools) {
            NameDescriptionItem item = new NameDescriptionItem();
            item.setName(tool.getName());
            item.setDescription(tool.getDescription());
            items.add(item);
        }

        ret.put("tools", items);
        if (items.isEmpty()) {
            ret.put("hint", "not found any tools, maybe you need list `" + ContextAppMcpToolProvider.DEFAULT_NAME + "` provider");
        } else {
            ret.put("hint", items.size() + " tools found, next you maybe need use `" + NAME_LOAD_TOOLS + "` to load tools");
        }
        return ret;
    }

    @Tool(value = NAME_SEARCH_TOOLS,
            tags = {
                    AiTags.AUTO_VALUE,
                    AiTags.READONLY_VALUE
            },
            description = "search tool in all tool provider(s) which name or description partial matched regex. Note: use `^$` to full match, implements by java `matcher.find()`"
    )
    public Map<String, Object> search_tools(
            @ToolParam(value = "regex", description = "the regex for search , use java style, for example \"file|read|write\" or \"(?i)command\"")
            String regex) {
        Map<String, Object> ret = new HashMap<>();
        List<ToolDefinition> tools = toolManager.listTools();
        Pattern pattern = Pattern.compile(regex);

        List<NameDescriptionItem> items = new ArrayList<>();
        for (ToolDefinition tool : tools) {
            Matcher matcher = pattern.matcher(tool.getName());
            if (matcher.find()) {
                NameDescriptionItem item = new NameDescriptionItem();
                item.setName(tool.getName());
                item.setDescription(tool.getDescription());
                items.add(item);
                continue;
            }
            matcher = pattern.matcher(tool.getDescription());
            if (matcher.find()) {
                NameDescriptionItem item = new NameDescriptionItem();
                item.setName(tool.getName());
                item.setDescription(tool.getDescription());
                items.add(item);
                continue;
            }
        }

        ret.put("tools", items);
        if (items.isEmpty()) {
            ret.put("hint", "not found any tools, maybe you need list `" + ContextAppMcpToolProvider.DEFAULT_NAME + "` provider");
        } else {
            ret.put("hint", items.size() + " tools found, next you maybe need use `" + NAME_LOAD_TOOLS + "` to load tools");
        }
        return ret;
    }

    @Tool(value = NAME_LOAD_TOOLS,
            tags = {
                    AiTags.AUTO_VALUE,
                    AiTags.READONLY_VALUE
            },
            description = "load tools by tool name(s)"
    )
    public Map<String, Object> load_tools_by_names(
            @ToolParam(value = "toolNames", description = "tool name(s), tool name must from `" + NAME_LIST_TOOLS + "` returns, for example [\"app_context.current_time\"] or [\"file.read_text\", \"command\"]")
            List<String> toolNames) {

        if (toolNames == null) {
            toolNames = new ArrayList<>();
        }
        List<ToolDefinition> managerTools = toolManager.listTools();

        List<ToolDefinition> tools = new ArrayList<>();
        for (ToolDefinition managerTool : managerTools) {
            String name = managerTool.getName();
            if (toolNames.contains(name)) {
                tools.add(managerTool);
            }
        }

        synchronized (this) {
            List<ToolDefinition> req = getLoadedTools();
            req.addAll(tools);
        }

        List<NameDescriptionItem> items = new ArrayList<>();
        Set<String> loaded = new HashSet<>();
        for (ToolDefinition tool : tools) {
            loaded.add(tool.getName());

            NameDescriptionItem item = new NameDescriptionItem();
            item.setName(tool.getName());
            item.setDescription(tool.getDescription());
            items.add(item);
        }

        Set<String> notLoad = new HashSet<>();
        for (String toolName : toolNames) {
            if (!loaded.contains(toolName)) {
                notLoad.add(toolName);
            }
        }

        if (!notLoad.isEmpty()) {
            throw new IllegalArgumentException("you should use `" + NAME_LIST_TOOLS + "` returns tool names, those tool not found: " + notLoad);
        }

        Map<String, Object> ret = new HashMap<>();
        ret.put("summary", "loaded " + items.size() + " tools.");
        ret.put("loadedTools", items);


        return ret;
    }

}
