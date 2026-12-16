package i2f.springboot.ops.agent.support;

import i2f.ai.std.agent.hitl.tools.DynamicToolLoaderTools;
import i2f.ai.std.agent.hitl.tools.RecycleTools;
import i2f.ai.std.rag.RagTools;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.ToolRawHelper;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.schema.JsonSchemaAnnotationResolver;
import i2f.springboot.ai.rags.MemoryTools;
import i2f.springboot.ai.tools.McpProviderTools;
import i2f.springboot.ops.agent.data.AgentOperateDto;
import i2f.springboot.ops.agent.service.AgentActiveRun;
import i2f.springboot.ops.agent.util.AgentJsonUtil;
import i2f.springboot.ops.openai.async.AsyncTaskMessage;
import i2f.springboot.ops.openai.tool.impl.LoopEngineeringTools;
import i2f.springboot.ops.openai.tool.impl.SessionRecordTools;
import i2f.springboot.ops.openai.tool.impl.TmpFileTools;
import i2f.springboot.ops.openai.tool.impl.TruthStoreTools;

import java.util.*;

/**
 * Agent 请求级工具管理器包装器
 * <p>
 * 每个 /stream 请求临时创建一个实例，在共享的 Spring {@link ToolManager}（通常是
 * {@code ContextMcpToolGatewayManager}，工具名带 provider 前缀）之外，补齐基座所需的
 * 本地工具（{@link RecycleTools}、{@link DynamicToolLoaderTools}），并完成以下适配：
 * <ul>
 *     <li>按请求开关过滤工具（对齐旧 {@code filterRequestTools}：Memories/Truth/Skills/Rags/LruTools），
 *     同时屏蔽旧回收工具与旧 McpProviderTools，避免与基座实现重复</li>
 *     <li>本地工具调用通过 {@link ToolRawHelper#invokeTool} 执行</li>
 *     <li>拦截工具特殊返回值：{@link TmpFileTools.FileAttachMessage}、{@link AsyncTaskMessage}，
 *     收集到 {@link AgentActiveRun} 并返回其 content 作为工具结果</li>
 *     <li>计算固定工具集合（对齐旧控制器固定工具判定），供 LRU 前置保护使用</li>
 * </ul>
 * <p>
 * 说明：包装器在构造时仅依赖请求参数与共享 delegate，先于 {@link AgentActiveRun} 创建；
 * 创建 ActiveRun 后通过 {@link #bindRun(AgentActiveRun)} 绑定，用于收集工具特殊返回值。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc Agent 请求级工具管理器包装器
 */
public class AgentToolManagerWrapper implements ToolManager {

    /**
     * 旧 openai 包回收工具（基于 req.recycleMap），统一替换为基座 RecycleTools（基于 session.recycleMap）
     */
    private static final Class<?> LEGACY_RECYCLE_TOOLS_CLASS = i2f.springboot.ops.openai.tool.impl.RecycleTools.class;

    private final ToolManager delegate;

    private final AgentOperateDto req;

    /**
     * 是否启用回收工具（工具消息回收 / 工具参数回收任一开启即可）
     */
    private final boolean recycleEnabled;

    /**
     * 本地工具原始定义（可调用集合，包含未通过开关过滤的原始条目）
     */
    private final Map<String, ToolRawDefinition> localToolMap;

    /**
     * 对外暴露的工具定义（已按请求开关过滤，本地优先 + delegate 合并）
     */
    private final Map<String, ToolDefinition> toolMap;

    /**
     * 对外暴露的工具列表（不可变，顺序稳定）
     */
    private final List<ToolDefinition> tools;

    /**
     * 本次请求运行期上下文（创建 ActiveRun 后绑定，用于收集附件/异步任务消息）
     */
    private volatile AgentActiveRun run;

    /**
     * @param delegate       共享的 Spring 工具管理器（可为空，为空时仅暴露本地工具）
     * @param req            本次请求参数（非空）
     * @param localToolBeans 额外的本地工具 bean（可为空；基座 RecycleTools / DynamicToolLoaderTools
     *                       未显式提供时会自动补齐）
     */
    public AgentToolManagerWrapper(ToolManager delegate, AgentOperateDto req, Collection<Object> localToolBeans) {
        if (req == null) {
            throw new IllegalArgumentException("request must not be null!");
        }
        this.delegate = delegate;
        this.req = req;
        this.recycleEnabled = req.isEnableRecycleToolMessage() || req.isEnableRecycleToolArgument();

        Map<String, ToolRawDefinition> localMap = new LinkedHashMap<>();
        boolean hasBaseRecycle = false;
        boolean hasBaseDynamicLoader = false;
        if (localToolBeans != null) {
            for (Object bean : localToolBeans) {
                if (bean == null) {
                    continue;
                }
                if (bean instanceof RecycleTools) {
                    hasBaseRecycle = true;
                }
                if (bean instanceof DynamicToolLoaderTools) {
                    hasBaseDynamicLoader = true;
                }
                Map<String, ToolRawDefinition> parsed = ToolRawHelper.parseTools(JsonSchemaAnnotationResolver.INSTANCE, bean);
                localMap.putAll(parsed);
            }
        }

        // 基座 DynamicToolLoaderTools 不是 Spring bean：默认委托 delegate（保留 MCP provider 网关能力），
        // delegate 为空时委托自身，仅能列出本地工具
        if (!hasBaseDynamicLoader) {
            ToolManager loaderDelegate = delegate != null ? delegate : this;
            DynamicToolLoaderTools dynamicToolLoaderTools = new DynamicToolLoaderTools(loaderDelegate);
            Map<String, ToolRawDefinition> parsed = ToolRawHelper.parseTools(JsonSchemaAnnotationResolver.INSTANCE, dynamicToolLoaderTools);
            localMap.putAll(parsed);
        }
        // 基座 RecycleTools 不是 Spring bean：作为本地工具注入，读取 session.recycleMap
        if (!hasBaseRecycle) {
            RecycleTools recycleTools = new RecycleTools();
            Map<String, ToolRawDefinition> parsed = ToolRawHelper.parseTools(JsonSchemaAnnotationResolver.INSTANCE, recycleTools);
            localMap.putAll(parsed);
        }
        this.localToolMap = Collections.unmodifiableMap(localMap);

        Map<String, ToolDefinition> merged = new LinkedHashMap<>();
        for (Map.Entry<String, ToolRawDefinition> entry : localMap.entrySet()) {
            ToolRawDefinition definition = entry.getValue();
            if (!isAllowed(definition)) {
                continue;
            }
            merged.put(entry.getKey(), definition);
        }
        if (delegate != null) {
            List<ToolDefinition> delegateTools = delegate.listTools();
            if (delegateTools != null) {
                for (ToolDefinition tool : delegateTools) {
                    if (!isAllowed(tool)) {
                        continue;
                    }
                    String name = tool.getName();
                    if (name == null || name.isEmpty()) {
                        continue;
                    }
                    // 本地工具优先，避免 delegate 中同名带前缀工具覆盖基座本地工具
                    merged.putIfAbsent(name, tool);
                }
            }
        }
        this.toolMap = Collections.unmodifiableMap(merged);
        this.tools = Collections.unmodifiableList(new ArrayList<>(merged.values()));
    }

    /**
     * 绑定本次请求运行期上下文（用于收集工具返回的附件/异步任务消息）
     */
    public void bindRun(AgentActiveRun run) {
        this.run = run;
    }

    @Override
    public List<ToolDefinition> listTools() {
        return tools;
    }

    @Override
    public boolean support(ToolBaseCallRequest request) {
        if (request == null || request.getName() == null || request.getName().isEmpty()) {
            return false;
        }
        return toolMap.containsKey(request.getName());
    }

    @Override
    public Object callTool(ToolBaseCallRequest request) throws Throwable {
        if (request == null || request.getName() == null || request.getName().isEmpty()) {
            throw new IllegalArgumentException("tool call request name must not be empty!");
        }
        String name = request.getName();
        if (!toolMap.containsKey(name)) {
            throw new IllegalArgumentException("cannot found tool definition: " + name);
        }

        ToolRawDefinition localRaw = localToolMap.get(name);
        Object ret;
        if (localRaw != null) {
            Map<String, Object> argumentsMap = parseArguments(request.getArguments());
            ret = ToolRawHelper.invokeTool(localRaw, argumentsMap);
        } else {
            if (delegate == null || !delegate.support(request)) {
                throw new IllegalArgumentException("cannot found tool definition: " + name);
            }
            ret = delegate.callTool(request);
        }
        return interceptResult(ret);
    }

    /**
     * 解析工具调用 JSON 参数；空参数视为空 map，解析失败给出明确错误
     */
    protected Map<String, Object> parseArguments(String arguments) {
        if (arguments == null || arguments.trim().isEmpty()) {
            return new HashMap<>();
        }
        try {
            Map<String, Object> map = AgentJsonUtil.readMap(arguments);
            return map == null ? new HashMap<>() : map;
        } catch (Throwable e) {
            throw new IllegalArgumentException("parse tool arguments error: " + e.getMessage(), e);
        }
    }

    /**
     * 拦截工具特殊返回值：收集附件/异步任务消息，并返回其 content 作为工具结果
     */
    protected Object interceptResult(Object ret) {
        if (ret instanceof TmpFileTools.FileAttachMessage) {
            TmpFileTools.FileAttachMessage msg = (TmpFileTools.FileAttachMessage) ret;
            AgentActiveRun current = this.run;
            if (current != null) {
                current.getToolFileMessages().add(msg);
            }
            return msg.getContent();
        }
        if (ret instanceof AsyncTaskMessage) {
            AsyncTaskMessage msg = (AsyncTaskMessage) ret;
            AgentActiveRun current = this.run;
            if (current != null) {
                current.getAsyncTaskMessages().add(msg);
            }
            return msg.getContent();
        }
        return ret;
    }

    /**
     * 按本次请求开关判定工具是否允许暴露
     */
    protected boolean isAllowed(ToolDefinition tool) {
        if (tool == null || tool.getName() == null || tool.getName().isEmpty()) {
            return false;
        }
        ToolRawDefinition raw = ToolRawHelper.extractRawDefinition(tool);
        Class<?> bindClass = raw == null ? null : raw.getBindClass();
        if (bindClass == null) {
            return true;
        }
        // 旧回收工具屏蔽，统一使用基座 RecycleTools（基于 session.recycleMap）
        if (LEGACY_RECYCLE_TOOLS_CLASS.isAssignableFrom(bindClass)) {
            return false;
        }
        // 旧 McpProviderTools 屏蔽，统一使用基座 DynamicToolLoaderTools
        if (McpProviderTools.class.isAssignableFrom(bindClass)) {
            return false;
        }
        if (!req.isEnableMemories() && MemoryTools.class.isAssignableFrom(bindClass)) {
            return false;
        }
        if (!req.isEnableTruth() && TruthStoreTools.class.isAssignableFrom(bindClass)) {
            return false;
        }
        if (!req.isEnableSkills() && SkillsTools.class.isAssignableFrom(bindClass)) {
            return false;
        }
        if (!req.isEnableRags() && RagTools.class.isAssignableFrom(bindClass)) {
            return false;
        }
        if (!req.isEnableLruTools() && DynamicToolLoaderTools.class.isAssignableFrom(bindClass)) {
            return false;
        }
        if (!recycleEnabled && RecycleTools.class.isAssignableFrom(bindClass)) {
            return false;
        }
        return true;
    }

    /**
     * 计算本次请求的固定工具集合（实例方法，读取已绑定的 ActiveRun 附件标记）
     */
    public LinkedHashSet<String> collectFixedToolNames() {
        AgentActiveRun current = this.run;
        boolean hasAttachFiles = current != null && current.getHasAttachFiles().get();
        return collectFixedToolNames(req, hasAttachFiles, tools);
    }

    /**
     * 计算固定工具集合：基于实际暴露的工具名，用 contains 匹配以兼容 delegate 的 provider 前缀
     * <p>
     * 判定顺序与旧控制器保持一致：McpProvider（基座 DynamicToolLoaderTools）/SessionRecord 无条件；
     * 其余按请求开关决定是否加入对应工具类的全部工具名。
     */
    public static LinkedHashSet<String> collectFixedToolNames(AgentOperateDto req,
                                                              boolean hasAttachFiles,
                                                              List<ToolDefinition> tools) {
        LinkedHashSet<String> ret = new LinkedHashSet<>();
        if (req == null || tools == null || tools.isEmpty()) {
            return ret;
        }
        List<Set<String>> checkNameGroups = new ArrayList<>();
        // 动态工具加载器（替换旧 McpProviderTools，工具名一致）与 SessionRecordTools 无条件固定
        checkNameGroups.add(DynamicToolLoaderTools.toolNames());
        checkNameGroups.add(McpProviderTools.toolNames());
        checkNameGroups.add(SessionRecordTools.toolNames());
        if (hasAttachFiles) {
            checkNameGroups.add(TmpFileTools.toolNames());
        }
        if (req.isEnableTruth()) {
            checkNameGroups.add(TruthStoreTools.toolNames());
        }
        if (req.isEnableMemories()) {
            checkNameGroups.add(MemoryTools.toolNames());
        }
        if (req.isEnableRecycleToolMessage() || req.isEnableRecycleToolArgument()) {
            checkNameGroups.add(RecycleTools.toolNames());
        }
        if (req.isEnableLoopEngineering()) {
            checkNameGroups.add(LoopEngineeringTools.toolNames());
        }
        for (ToolDefinition tool : tools) {
            if (tool == null || tool.getName() == null || tool.getName().isEmpty()) {
                continue;
            }
            String name = tool.getName();
            if (matchesAny(name, checkNameGroups)) {
                ret.add(name);
            }
        }
        return ret;
    }

    protected static boolean matchesAny(String name, List<Set<String>> checkNameGroups) {
        for (Set<String> names : checkNameGroups) {
            if (names == null || names.isEmpty()) {
                continue;
            }
            for (String checkName : names) {
                if (checkName == null || checkName.isEmpty()) {
                    continue;
                }
                if (name.contains(checkName)) {
                    return true;
                }
            }
        }
        return false;
    }
}
