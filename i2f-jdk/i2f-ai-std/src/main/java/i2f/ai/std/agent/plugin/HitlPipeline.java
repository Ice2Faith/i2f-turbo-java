package i2f.ai.std.agent.plugin;

import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.agent.plugin.approval.ApprovalPolicy;
import i2f.ai.std.agent.plugin.compress.HistoryCompressPolicy;
import i2f.ai.std.agent.plugin.compress.SummaryGenerator;
import i2f.ai.std.agent.plugin.message.MessageCodec;
import i2f.ai.std.agent.plugin.message.MessageLifecycleHook;
import i2f.ai.std.agent.plugin.model.ModelCallAround;
import i2f.ai.std.agent.plugin.model.ModelCallHook;
import i2f.ai.std.agent.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.plugin.registry.UnmodifiableHitlPluginRegistry;
import i2f.ai.std.agent.plugin.tool.ToolCallAround;
import i2f.ai.std.agent.plugin.tool.ToolContributor;
import i2f.ai.std.agent.plugin.tool.ToolFilter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HitlAgent 插件管线（不可变快照）
 * <p>
 * 由 {@link HitlPluginRegistry} 解析出各扩展点能力列表，构造时一次性快照，单轮推理过程中不再变化。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 插件管线快照
 */
public class HitlPipeline {

    protected final UnmodifiableHitlPluginRegistry registry;
    protected final List<PromptContributor> promptContributors;
    protected final List<MessageLifecycleHook> messageLifecycleHooks;
    protected final List<MessageCodec> messageCodecs;
    protected final List<HistoryCompressPolicy> historyCompressPolicies;
    protected final List<SummaryGenerator> summaryGenerators;
    protected final List<ModelCallHook> modelCallHooks;
    protected final List<ModelCallAround> modelCallArounds;
    protected final List<ToolFilter> toolFilters;
    protected final List<ToolContributor> toolContributors;
    protected final List<ToolCallAround> toolCallArounds;
    protected final List<ApprovalPolicy> approvalPolicies;
    protected final Map<String, MessageCodec> messageCodecMap;

    public HitlPipeline(HitlPluginRegistry registry) {
        if (registry == null) {
            this.registry = HitlPluginRegistry.empty();
        } else if (registry instanceof UnmodifiableHitlPluginRegistry) {
            this.registry = (UnmodifiableHitlPluginRegistry) registry;
        } else {
            // 动态注册表：构造时一次性快照为不可变集合，避免各能力列表重复查询容器
            this.registry = HitlPluginRegistry.of(registry.plugins());
        }
        this.promptContributors = this.registry.pluginsOf(PromptContributor.class);
        this.messageLifecycleHooks = this.registry.pluginsOf(MessageLifecycleHook.class);
        this.messageCodecs = this.registry.pluginsOf(MessageCodec.class);
        this.historyCompressPolicies = this.registry.pluginsOf(HistoryCompressPolicy.class);
        this.summaryGenerators = this.registry.pluginsOf(SummaryGenerator.class);
        this.modelCallHooks = this.registry.pluginsOf(ModelCallHook.class);
        this.modelCallArounds = this.registry.pluginsOf(ModelCallAround.class);
        this.toolFilters = this.registry.pluginsOf(ToolFilter.class);
        this.toolContributors = this.registry.pluginsOf(ToolContributor.class);
        this.toolCallArounds = this.registry.pluginsOf(ToolCallAround.class);
        this.approvalPolicies = this.registry.pluginsOf(ApprovalPolicy.class);

        Map<String, MessageCodec> codecMap = new LinkedHashMap<>();
        for (MessageCodec codec : this.messageCodecs) {
            if (codec != null && codec.type() != null) {
                codecMap.put(codec.type(), codec);
            }
        }
        this.messageCodecMap = Collections.unmodifiableMap(codecMap);
    }

    public HitlPluginRegistry registry() {
        return registry;
    }

    public List<HitlAgentPlugin> plugins() {
        return registry.plugins();
    }

    public List<PromptContributor> promptContributors() {
        return promptContributors;
    }

    public List<MessageLifecycleHook> messageLifecycleHooks() {
        return messageLifecycleHooks;
    }

    public List<MessageCodec> messageCodecs() {
        return messageCodecs;
    }

    public List<HistoryCompressPolicy> historyCompressPolicies() {
        return historyCompressPolicies;
    }

    public List<SummaryGenerator> summaryGenerators() {
        return summaryGenerators;
    }

    public List<ModelCallHook> modelCallHooks() {
        return modelCallHooks;
    }

    public List<ModelCallAround> modelCallArounds() {
        return modelCallArounds;
    }

    public List<ToolFilter> toolFilters() {
        return toolFilters;
    }

    public List<ToolContributor> toolContributors() {
        return toolContributors;
    }

    public List<ToolCallAround> toolCallArounds() {
        return toolCallArounds;
    }

    public List<ApprovalPolicy> approvalPolicies() {
        return approvalPolicies;
    }

    /**
     * 按消息类型查找插件注册的消息编解码器
     */
    public MessageCodec messageCodec(String type) {
        if (type == null) {
            return null;
        }
        return messageCodecMap.get(type);
    }

    /**
     * 解析第一个启用的摘要生成器；无自定义时返回 null（由调用方使用内置摘要消息）
     */
    public SummaryGenerator enabledSummaryGenerator(HitlAgentSession session) {
        if (session == null) {
            return null;
        }
        for (SummaryGenerator generator : summaryGenerators) {
            if (generator == null) {
                continue;
            }
            if (HitlPluginSupport.isEnabled(generator, session)) {
                return generator;
            }
        }
        return null;
    }
}
