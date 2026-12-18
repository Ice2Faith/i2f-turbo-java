package i2f.ai.std.agent.hitl.service;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.tools.DynamicToolLoaderTools;
import i2f.ai.std.agent.hitl.tools.RecycleTools;
import i2f.ai.std.rag.RagTools;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.ToolRawHelper;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;

import java.lang.reflect.Method;
import java.util.*;

/**
 * Hitl 声明式服务请求级工具管理器
 * <p>
 * 将 {@code @AiTools} 解析出的本地工具与基座运行时 {@link ToolManager} 合并，并完成：
 * <ul>
 *     <li>本地工具优先覆盖基座同名工具</li>
 *     <li>按 {@code @AiTools.tags} 进行工具标签过滤（无标签工具保留，框架固定工具豁免）</li>
 *     <li>技能工具重定向到按 {@code @AiSkills.tags} 过滤后的 {@link SkillsTools} 实例</li>
 *     <li>{@code @AiSkills(enable = false)} 时隐藏技能工具</li>
 *     <li>本地 raw 工具调用（支持 {@link AiTags#RETRYABLE_VALUE} 重试）</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Hitl 声明式服务请求级工具管理器
 */
public class HitlServiceToolManager implements ToolManager {

    protected static final List<String> SKILL_FIXED_TOOL_SUFFIXES = Collections.unmodifiableList(Arrays.asList(
            SkillsTools.SKILL_SEARCH,
            SkillsTools.GET_SKILL_DOCUMENT,
            SkillsTools.GET_SKILL_RESOURCE,
            SkillsTools.RUN_SKILL_SCRIPT
    ));

    protected static final List<String> RAG_FIXED_TOOL_SUFFIXES = Collections.unmodifiableList(Arrays.asList(
            RagTools.RAG_SEARCH,
            RagTools.RAG_NEARBY
    ));

    protected static final Set<String> DYNAMIC_LOADER_TOOL_NAMES =
            Collections.unmodifiableSet(DynamicToolLoaderTools.toolNames());
    protected static final Set<String> RECYCLE_TOOL_NAMES =
            Collections.unmodifiableSet(RecycleTools.toolNames());

    protected final ToolManager delegate;
    protected final Map<String, ToolRawDefinition> localTools;
    protected final IJsonSerializer jsonSerializer;
    protected final Set<String> includeToolTags;
    protected final SkillsTools skillsTools;
    protected final boolean skillsEnabled;
    protected final HitlAgentContext context;

    public HitlServiceToolManager(ToolManager delegate,
                                  Map<String, ToolRawDefinition> localTools,
                                  IJsonSerializer jsonSerializer,
                                  Set<String> includeToolTags,
                                  SkillsTools skillsTools,
                                  boolean skillsEnabled,
                                  HitlAgentContext context) {
        this.delegate = delegate;
        this.localTools = localTools == null ? new LinkedHashMap<>() : new LinkedHashMap<>(localTools);
        this.jsonSerializer = jsonSerializer == null ? new Json2Serializer() : jsonSerializer;
        this.includeToolTags = includeToolTags == null ? new LinkedHashSet<>() : new LinkedHashSet<>(includeToolTags);
        this.skillsTools = skillsTools;
        this.skillsEnabled = skillsEnabled;
        this.context = context;
    }

    /**
     * 无本地工具、无标签过滤、无需技能工具重定向时直接透传基座管理器
     */
    protected boolean isPassThrough() {
        return localTools.isEmpty()
                && includeToolTags.isEmpty()
                && skillsEnabled
                && skillsTools == null;
    }

    @Override
    public List<ToolDefinition> listTools() {
        if (isPassThrough()) {
            if (delegate == null) {
                return new ArrayList<>();
            }
            List<ToolDefinition> baseList = delegate.listTools();
            return baseList == null ? new ArrayList<>() : new ArrayList<>(baseList);
        }

        Map<String, ToolDefinition> merged = new LinkedHashMap<>();
        for (ToolRawDefinition raw : localTools.values()) {
            if (raw == null) {
                continue;
            }
            ToolDefinition def = overrideSkillsTool(raw);
            if (def != null && isAllowed(def)) {
                merged.put(def.getName(), def);
            }
        }

        if (delegate != null) {
            List<ToolDefinition> baseList = delegate.listTools();
            if (baseList != null) {
                for (ToolDefinition tool : baseList) {
                    if (tool == null || tool.getName() == null || tool.getName().isEmpty()) {
                        continue;
                    }
                    // 本地工具优先，不覆盖同名本地工具
                    if (merged.containsKey(tool.getName())) {
                        continue;
                    }
                    ToolDefinition def = overrideSkillsTool(tool);
                    if (def != null && isAllowed(def)) {
                        merged.put(def.getName(), def);
                    }
                }
            }
        }

        return new ArrayList<>(merged.values());
    }

    @Override
    public boolean support(ToolBaseCallRequest request) {
        if (request == null || request.getName() == null || request.getName().isEmpty()) {
            return false;
        }
        if (isPassThrough()) {
            return delegate != null && delegate.support(request);
        }
        return findMergedTool(request.getName()) != null;
    }

    @Override
    public Object callTool(ToolBaseCallRequest request) throws Throwable {
        if (request == null || request.getName() == null || request.getName().isEmpty()) {
            throw new IllegalArgumentException("tool call request name must not be empty!");
        }
        String name = request.getName();

        if (isPassThrough()) {
            if (delegate == null) {
                throw new IllegalArgumentException("cannot found tool definition: " + name);
            }
            return delegate.callTool(request);
        }

        ToolRawDefinition localRaw = localTools.get(name);
        if (localRaw != null) {
            ToolDefinition def = overrideSkillsTool(localRaw);
            if (def == null || !isAllowed(def)) {
                throw new IllegalArgumentException("cannot found tool definition: " + name);
            }
            ToolRawDefinition raw = ToolRawHelper.extractRawDefinition(def);
            if (raw != null) {
                return invokeRawTool(raw, request);
            }
        }

        if (delegate != null) {
            ToolDefinition found = findTool(delegate.listTools(), name);
            if (found != null) {
                ToolDefinition def = overrideSkillsTool(found);
                if (def == null || !isAllowed(def)) {
                    throw new IllegalArgumentException("cannot found tool definition: " + name);
                }
                if (def != found) {
                    ToolRawDefinition raw = ToolRawHelper.extractRawDefinition(def);
                    if (raw != null) {
                        return invokeRawTool(raw, request);
                    }
                }
                if (delegate.support(request)) {
                    return delegate.callTool(request);
                }
            }
        }

        throw new IllegalArgumentException("cannot found tool definition: " + name);
    }

    protected ToolDefinition findMergedTool(String name) {
        if (name == null) {
            return null;
        }
        for (ToolDefinition tool : listTools()) {
            if (tool != null && name.equals(tool.getName())) {
                return tool;
            }
        }
        return null;
    }

    protected ToolDefinition findTool(List<ToolDefinition> tools, String name) {
        if (tools == null || name == null) {
            return null;
        }
        for (ToolDefinition tool : tools) {
            if (tool != null && name.equals(tool.getName())) {
                return tool;
            }
        }
        return null;
    }

    /**
     * 技能工具处理：技能禁用时过滤；存在技能标签过滤包装时把技能工具重定向到包装后的 SkillsTools
     */
    protected ToolDefinition overrideSkillsTool(ToolDefinition tool) {
        if (tool == null) {
            return null;
        }
        ToolRawDefinition raw = ToolRawHelper.extractRawDefinition(tool);
        if (isSkillsToolRaw(raw)) {
            if (!skillsEnabled) {
                return null;
            }
            if (skillsTools != null && raw.getBindTarget() != skillsTools) {
                return copyRawWithTarget(raw, skillsTools);
            }
            return tool;
        }
        if (!skillsEnabled && isSkillToolName(tool.getName())) {
            return null;
        }
        return tool;
    }

    protected boolean isSkillsToolRaw(ToolRawDefinition raw) {
        if (raw == null) {
            return false;
        }
        Object target = raw.getBindTarget();
        if (target instanceof SkillsTools) {
            return true;
        }
        Class<?> bindClass = raw.getBindClass();
        if (bindClass != null && SkillsTools.class.isAssignableFrom(bindClass)) {
            return true;
        }
        Method method = raw.tryExtraNativeMethod();
        return method != null && SkillsTools.class.isAssignableFrom(method.getDeclaringClass());
    }

    protected static boolean isSkillToolName(String name) {
        return endsWithAny(name, SKILL_FIXED_TOOL_SUFFIXES);
    }

    /**
     * 工具是否允许暴露
     */
    protected boolean isAllowed(ToolDefinition def) {
        if (def == null || def.getName() == null || def.getName().isEmpty()) {
            return false;
        }
        if (!skillsEnabled && isSkillToolName(def.getName())) {
            return false;
        }
        if (includeToolTags == null || includeToolTags.isEmpty()) {
            return true;
        }
        if (isFixedTool(def)) {
            return true;
        }
        return hasAnyTagsFilter(def.getTags(), includeToolTags);
    }

    /**
     * 框架固定工具豁免标签过滤：动态加载器、技能、RAG、回收工具
     */
    protected boolean isFixedTool(ToolDefinition def) {
        String name = def == null ? null : def.getName();
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (context != null && context.isEnableLruTools() && endsWithAny(name, DYNAMIC_LOADER_TOOL_NAMES)) {
            return true;
        }
        if (skillsEnabled && endsWithAny(name, SKILL_FIXED_TOOL_SUFFIXES)) {
            return true;
        }
        if (context != null && context.isEnableRags() && endsWithAny(name, RAG_FIXED_TOOL_SUFFIXES)) {
            return true;
        }
        if (context != null
                && (context.isEnableRecycleToolMessage() || context.isEnableRecycleToolArgument())
                && endsWithAny(name, RECYCLE_TOOL_NAMES)) {
            return true;
        }
        return false;
    }

    protected ToolRawDefinition copyRawWithTarget(ToolRawDefinition raw, Object bindTarget) {
        ToolRawDefinition copy = new ToolRawDefinition();
        copy.setJsonSchema(raw.getJsonSchema());
        copy.setName(raw.getName());
        copy.setDescription(raw.getDescription());
        copy.setParameterNames(raw.getParameterNames());
        copy.setTags(raw.getTags());
        copy.setBindMethod(raw.getBindMethod());
        copy.setBindClass(raw.getBindClass());
        copy.setBindTarget(bindTarget);
        return copy;
    }

    protected Object invokeRawTool(ToolRawDefinition raw, ToolBaseCallRequest request) throws Throwable {
        Map<String, Object> argumentsMap = new HashMap<>();
        String arguments = request == null ? null : request.getArguments();
        if (arguments != null && !arguments.trim().isEmpty()) {
            Map<String, Object> parsed = jsonSerializer.deserializeAsMap(arguments);
            if (parsed != null) {
                argumentsMap = parsed;
            }
        }

        Set<String> tags = raw.getTags();
        int tryCount = (tags != null && tags.contains(AiTags.RETRYABLE_VALUE)) ? 3 : 1;
        double sleepTs = 300;
        Throwable lastError = null;

        while (tryCount > 0) {
            try {
                return ToolRawHelper.invokeTool(raw, argumentsMap);
            } catch (Throwable e) {
                lastError = e;
            }
            tryCount--;
            if (tryCount <= 0) {
                break;
            }
            try {
                Thread.sleep((long) sleepTs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw ie;
            }
            sleepTs += 1200;
        }

        if (lastError != null) {
            throw lastError;
        }
        throw new IllegalStateException("tool invoke failed: " + raw.getName());
    }

    protected static boolean endsWithAny(String name, Iterable<String> suffixes) {
        if (name == null || suffixes == null) {
            return false;
        }
        for (String suffix : suffixes) {
            if (suffix != null && name.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 标签过滤语义：所需标签为空或工具无标签时保留，否则任一所需标签命中即保留
     */
    public static boolean hasAnyTagsFilter(Collection<String> tags, Collection<String> requiredTags) {
        if (requiredTags == null || requiredTags.isEmpty()) {
            return true;
        }
        if (tags == null || tags.isEmpty()) {
            return true;
        }
        for (String requiredTag : requiredTags) {
            if (requiredTag != null && tags.contains(requiredTag)) {
                return true;
            }
        }
        return false;
    }
}
