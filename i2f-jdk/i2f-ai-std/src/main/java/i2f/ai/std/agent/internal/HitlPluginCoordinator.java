package i2f.ai.std.agent.internal;

import i2f.ai.std.agent.HitlAgent;
import i2f.ai.std.agent.HitlAgentContext;
import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.agent.HitlMessage;
import i2f.ai.std.agent.event.HitlAgentEventType;
import i2f.ai.std.agent.plugin.HitlPipeline;
import i2f.ai.std.agent.plugin.HitlPluginRegistry;
import i2f.ai.std.agent.plugin.HitlPluginSupport;
import i2f.ai.std.agent.plugin.HitlTurnContext;
import i2f.ai.std.agent.plugin.compress.CompressDecision;
import i2f.ai.std.agent.plugin.compress.HistoryCompressPolicy;
import i2f.ai.std.agent.plugin.impl.HitlBuiltinPlugins;
import i2f.ai.std.agent.plugin.impl.HitlLegacyAdapterPlugins;
import i2f.ai.std.agent.plugin.message.HitlMessageStage;
import i2f.ai.std.agent.plugin.message.MessageCodec;
import i2f.ai.std.agent.plugin.message.MessageLifecycleHook;
import i2f.ai.std.agent.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.plugin.prompt.PromptSection;
import i2f.ai.std.agent.plugin.registry.UnmodifiableHitlPluginRegistry;
import i2f.ai.std.agent.plugin.tool.ToolContributor;
import i2f.ai.std.agent.plugin.tool.ToolFilter;
import i2f.ai.std.agent.runtime.HitlRuntimeContext;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 插件管线协调组件
 * <p>
 * 负责会话管线快照组装与缓存、轮次上下文创建、提示词与工具阶段装配、
 * 消息编解码与生命周期阶段钩子、历史压缩决策应用与消息归档。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 插件管线装配与消息阶段协作
 */
public class HitlPluginCoordinator {

    protected final HitlAgent agent;

    public HitlPluginCoordinator(HitlAgent agent) {
        this.agent = agent;
    }

    /**
     * 构建会话生效的插件管线快照
     * <p>
     * 合并优先级从低到高：内置默认插件 → 旧 API 适配器 → 容器插件（运行时上下文）→
     * Agent 级编程式插件 → Session 级编程式插件；同名插件后者覆盖前者。
     */
    public HitlPipeline buildPipeline(HitlAgentSession session) {
        HitlRuntimeContext runtime = agent.resolveRuntime(session);
        HitlPluginRegistry containerPlugins = runtime.plugins();
        HitlPluginRegistry agentPlugins = agent.getPlugins() == null ? HitlPluginRegistry.empty() : agent.getPlugins();
        HitlPluginRegistry sessionPlugins = session == null ? HitlPluginRegistry.empty() : session.pluginRegistry();
        UnmodifiableHitlPluginRegistry merged = HitlPluginRegistry.merge(
                HitlBuiltinPlugins.registry(),
                HitlLegacyAdapterPlugins.registry(),
                containerPlugins == null ? HitlPluginRegistry.empty() : containerPlugins,
                agentPlugins,
                sessionPlugins == null ? HitlPluginRegistry.empty() : sessionPlugins
        );
        return new HitlPipeline(merged);
    }

    /**
     * 解析会话当前生效的插件管线（脏标记为 true 或缺失时双检重建）
     */
    public HitlPipeline resolvePipeline(HitlAgentSession session) {
        return ensurePipeline(session);
    }

    /**
     * 获取会话缓存的插件管线快照，脏标记为 true 或缺失时双检重建
     */
    public HitlPipeline ensurePipeline(HitlAgentSession session) {
        if (session.isPluginPipelineDirty() || session.getPluginPipeline() == null) {
            synchronized (session.mutex()) {
                if (session.isPluginPipelineDirty() || session.getPluginPipeline() == null) {
                    session.setPluginPipeline(agent.buildPipeline(session));
                    session.setPluginPipelineDirty(false);
                }
            }
        }
        HitlPipeline pipeline = session.getPluginPipeline();
        return pipeline == null ? new HitlPipeline(HitlPluginRegistry.empty()) : pipeline;
    }

    /**
     * 创建本轮推理插件上下文（每轮创建一次，单轮内管线快照不变）
     */
    public HitlTurnContext createTurnContext(HitlAgentSession session) {
        HitlTurnContext turn = new HitlTurnContext();
        turn.setSession(session);
        turn.setAgentContext(session.getContext());
        turn.setRuntime(agent.resolveRuntime(session));
        turn.setTurnIndex(session.getCurrentInferCount());
        turn.setExtensions(new LinkedHashMap<>());
        turn.setPipeline(ensurePipeline(session));
        return turn;
    }

    /**
     * 提示词阶段：收集全部启用的 PromptContributor 片段，按两级比较器稳定排序后
     * 统一重建系统消息前缀，并按片段声明的回显事件类型逐个发射；
     * 开关开启时 dynamic 槽位内容收集到 turn extensions（由 rewrite 阶段合并进尾消息），
     * 回显事件仍照常发射，保持 UI 行为不变
     */
    public void applyPromptContributors(HitlAgentSession session, HitlTurnContext turn) {
        HitlPipeline pipeline = turn.getPipeline();
        AiRequest modelReq = turn.getModelReq();
        if (pipeline == null || modelReq == null) {
            return;
        }
        List<PromptSection> sections = collectPromptSections(session, turn, pipeline);
        // 稳定排序：槽位类型优先（STABLE 前 / DYNAMIC 后），同类型标准槽位按声明序，
        // 自定义槽位排标准之后按 getSlot 字典序，同槽位按 order，注册顺序由稳定排序保持
        Collections.sort(sections, HitlDelegateCallSupport.PROMPT_SECTION_COMPARATOR);

        HitlAgentContext ctx = turn.getAgentContext();
        boolean delegated = ctx != null && ctx.isEnableDelegateCall();
        List<AiMessage> prefix = new ArrayList<>();
        for (PromptSection section : sections) {
            if (delegated && HitlDelegateCallSupport.isDynamicSlot(section.getSlot())) {
                // [enableDelegateCall] dynamic 槽位：content 收集到 turn extensions
                // （键 EXT_KEY_DYNAMIC_SYSTEM_SECTIONS），由 rewrite 阶段合并进尾消息 <system-reminders>
                HitlDelegateCallSupport.collectDynamicSystemSection(turn, section);
                emitPromptEcho(session, section);
                continue;
            }
            // 原逻辑：生成头部 SystemMessage
            prefix.add(new SystemMessage(section.getContent()));
            emitPromptEcho(session, section);
        }
        if (prefix.isEmpty()) {
            return;
        }
        List<AiMessage> messages = modelReq.getMessageList();
        List<AiMessage> rebuild = new ArrayList<>(prefix.size() + (messages == null ? 0 : messages.size()));
        rebuild.addAll(prefix);
        if (messages != null) {
            rebuild.addAll(messages);
        }
        modelReq.setMessageList(new CopyOnWriteArrayList<>(rebuild));
    }

    /**
     * 按片段声明的回显事件类型发射提示词回显（payload 仅用于 UI 回显，不进消息列表）
     */
    protected void emitPromptEcho(HitlAgentSession session, PromptSection section) {
        SystemMessage sysMsg = new SystemMessage(section.getContent());
        String eventType = section.getEventType();
        if (eventType == null || eventType.isEmpty()) {
            eventType = HitlAgentEventType.ECHO_SYSTEM_INJECT;
        }
        HitlEventEmitter.emit(session, eventType, HitlMessage.fromAiMessage(sysMsg));
    }

    /**
     * 收集启用的提示词片段，忽略空白内容
     */
    protected List<PromptSection> collectPromptSections(HitlAgentSession session, HitlTurnContext turn,
                                                        HitlPipeline pipeline) {
        List<PromptSection> sections = new ArrayList<>();
        for (PromptContributor contributor : pipeline.promptContributors()) {
            if (!HitlPluginSupport.isEnabled(contributor, session)) {
                continue;
            }
            List<PromptSection> list;
            try {
                list = contributor.contribute(turn);
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("contribute", contributor, e);
                continue;
            }
            if (list == null || list.isEmpty()) {
                continue;
            }
            for (PromptSection section : list) {
                if (section == null || section.getContent() == null || section.getContent().trim().isEmpty()) {
                    continue;
                }
                sections.add(section);
            }
        }
        return sections;
    }

    /**
     * 工具阶段：ToolManager.listTools + ToolContributor → ToolFilter 链 → 引擎保护名单保底 →
     * 发射 DEFINITION_TOOL 并填充本轮模型请求工具列表
     */
    public void applyToolStage(HitlAgentSession session, HitlTurnContext turn) {
        HitlAgentContext ctx = turn.getAgentContext();
        AiRequest modelReq = turn.getModelReq();
        if (ctx == null || !ctx.isEnableTools() || modelReq == null || turn.getPipeline() == null) {
            return;
        }
        HitlPipeline pipeline = turn.getPipeline();
        HitlRuntimeContext runtime = turn.getRuntime() == null ? agent.resolveRuntime(session) : turn.getRuntime();

        List<ToolDefinition> sourceTools = collectSourceTools(session, turn, runtime, pipeline);
        Set<String> protectedNames = collectFixedToolNames(sourceTools, ctx);
        List<ToolFilter> filters = collectEnabledFilters(session, turn, pipeline, protectedNames);
        List<ToolDefinition> tools = filterTools(session, turn, sourceTools, filters, protectedNames);

        // 逐个发射本轮暴露的工具定义
        for (ToolDefinition tool : tools) {
            if (tool == null) {
                continue;
            }
            HitlEventEmitter.emit(session, HitlAgentEventType.DEFINITION_TOOL, tool);
            modelReq.getToolList().add(tool);
        }
    }

    /**
     * 收集本轮候选工具：工具管理器清单 + 启用的 ToolContributor 贡献
     */
    protected List<ToolDefinition> collectSourceTools(HitlAgentSession session, HitlTurnContext turn,
                                                      HitlRuntimeContext runtime, HitlPipeline pipeline) {
        List<ToolDefinition> sourceTools = new ArrayList<>();
        ToolManager toolManager = runtime.toolManager();
        if (toolManager != null) {
            List<ToolDefinition> managerTools = toolManager.listTools();
            if (managerTools != null) {
                sourceTools.addAll(managerTools);
            }
        }
        for (ToolContributor contributor : pipeline.toolContributors()) {
            if (!HitlPluginSupport.isEnabled(contributor, session)) {
                continue;
            }
            try {
                List<ToolDefinition> contributed = contributor.contributeTools(turn);
                if (contributed != null) {
                    sourceTools.addAll(contributed);
                }
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("contributeTools", contributor, e);
            }
        }
        return sourceTools;
    }

    /**
     * 收集框架固定工具名（保护名单初值）
     */
    protected Set<String> collectFixedToolNames(List<ToolDefinition> sourceTools, HitlAgentContext ctx) {
        Set<String> protectedNames = new HashSet<>();
        for (ToolDefinition tool : sourceTools) {
            if (tool == null || tool.getName() == null) {
                continue;
            }
            if (HitlDelegateCallSupport.isFixedTool(tool, ctx)) {
                protectedNames.add(tool.getName());
            }
        }
        return protectedNames;
    }

    /**
     * 收集启用的过滤器并补充其声明的保护工具名
     */
    protected List<ToolFilter> collectEnabledFilters(HitlAgentSession session, HitlTurnContext turn,
                                                     HitlPipeline pipeline, Set<String> protectedNames) {
        List<ToolFilter> filters = new ArrayList<>();
        for (ToolFilter filter : pipeline.toolFilters()) {
            if (!HitlPluginSupport.isEnabled(filter, session)) {
                continue;
            }
            filters.add(filter);
            try {
                Set<String> names = filter.protectedToolNames(turn);
                if (names != null) {
                    for (String name : names) {
                        if (name != null) {
                            protectedNames.add(name);
                        }
                    }
                }
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("protectedToolNames", filter, e);
            }
        }
        return filters;
    }

    /**
     * 按序归约过滤链，并对被裁剪的受保护工具做尾部恢复
     */
    protected List<ToolDefinition> filterTools(HitlAgentSession session, HitlTurnContext turn,
                                               List<ToolDefinition> sourceTools, List<ToolFilter> filters,
                                               Set<String> protectedNames) {
        List<ToolDefinition> tools = new ArrayList<>(sourceTools);
        for (ToolFilter filter : filters) {
            List<ToolDefinition> filtered;
            try {
                filtered = filter.filter(turn, tools);
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("filter", filter, e);
                continue;
            }
            if (filtered != null) {
                tools = new ArrayList<>(filtered);
            }
        }

        // 保护名单保底：被裁剪掉的受保护工具恢复回列表尾部
        Set<String> currentNames = new HashSet<>(collectToolNames(tools));
        List<ToolDefinition> restore = new ArrayList<>();
        for (ToolDefinition tool : sourceTools) {
            if (tool == null || tool.getName() == null) {
                continue;
            }
            if (protectedNames.contains(tool.getName()) && !currentNames.contains(tool.getName())) {
                restore.add(tool);
                currentNames.add(tool.getName());
            }
        }
        tools.addAll(restore);
        return tools;
    }

    /**
     * 提取工具名列表（忽略空项）
     */
    protected List<String> collectToolNames(List<ToolDefinition> tools) {
        List<String> names = new ArrayList<>();
        for (ToolDefinition tool : tools) {
            if (tool == null || tool.getName() == null) {
                continue;
            }
            names.add(tool.getName());
        }
        return names;
    }

    /**
     * 将 HitlMessage 转换为 AiMessage：优先使用管线中该消息类型注册的 MessageCodec，未命中走内置转换
     */
    public AiMessage toAiMessage(HitlAgentSession session, HitlMessage msg) {
        if (msg == null) {
            return null;
        }
        MessageCodec codec = resolveMessageCodec(session, msg.getType());
        if (codec != null && HitlPluginSupport.isEnabled(codec, session)) {
            AiMessage ret;
            try {
                ret = codec.toAiMessage(msg);
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("toAiMessage", codec, e);
                ret = null;
            }
            if (ret != null) {
                return ret;
            }
        }
        return msg.toAiMessage();
    }

    /**
     * 将 AiMessage 转换为 HitlMessage：优先询问管线中的 MessageCodec（返回非 null 即采用），未命中走内置转换
     */
    public HitlMessage fromAiMessage(HitlAgentSession session, AiMessage aiMsg) {
        if (aiMsg == null) {
            return null;
        }
        if (session != null) {
            HitlPipeline pipeline = session.getPluginPipeline();
            if (pipeline == null) {
                pipeline = agent.resolvePipeline(session);
            }
            for (MessageCodec codec : pipeline.messageCodecs()) {
                if (!HitlPluginSupport.isEnabled(codec, session)) {
                    continue;
                }
                HitlMessage ret;
                try {
                    ret = codec.fromAiMessage(aiMsg);
                } catch (Throwable e) {
                    HitlPluginSupport.handleOrThrow("fromAiMessage", codec, e);
                    ret = null;
                }
                if (ret != null) {
                    return ret;
                }
            }
        }
        return HitlMessage.fromAiMessage(aiMsg);
    }

    /**
     * 深拷贝消息（用于历史归档）：优先使用该消息类型注册的 MessageCodec，未命中走内置拷贝
     */
    public HitlMessage copyMessage(HitlAgentSession session, HitlMessage msg) {
        if (msg == null) {
            return null;
        }
        MessageCodec codec = resolveMessageCodec(session, msg.getType());
        if (codec != null && HitlPluginSupport.isEnabled(codec, session)) {
            HitlMessage ret;
            try {
                ret = codec.copy(msg);
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("copy", codec, e);
                ret = null;
            }
            if (ret != null) {
                return ret;
            }
        }
        return msg.copy();
    }

    /**
     * 按消息类型解析管线中注册的 MessageCodec
     */
    public MessageCodec resolveMessageCodec(HitlAgentSession session, String type) {
        if (session == null || type == null) {
            return null;
        }
        HitlPipeline pipeline = session.getPluginPipeline();
        if (pipeline == null) {
            pipeline = agent.resolvePipeline(session);
        }
        return pipeline.messageCodec(type);
    }

    /**
     * 触发消息生命周期阶段钩子（观察类：异常隔离并通过 echo_error 上报）
     */
    public void fireMessageStage(HitlAgentSession session, HitlTurnContext turn, HitlMessageStage stage, HitlMessage msg) {
        if (session == null || stage == null) {
            return;
        }
        if (turn == null) {
            turn = agent.createTurnContext(session);
        }
        HitlPipeline pipeline = turn.getPipeline();
        if (pipeline == null) {
            pipeline = agent.resolvePipeline(session);
            turn.setPipeline(pipeline);
        }
        for (MessageLifecycleHook hook : pipeline.messageLifecycleHooks()) {
            boolean enabled;
            try {
                enabled = hook.enabled(session);
            } catch (Throwable e) {
                HitlPluginSupport.isolateError(session, "enabled", hook, e);
                continue;
            }
            if (!enabled) {
                continue;
            }
            try {
                hook.onMessage(stage, turn, msg);
            } catch (Throwable e) {
                HitlPluginSupport.isolateError(session, "onMessage:" + stage.name(), hook, e);
            }
        }
    }

    /**
     * 历史压缩与截断：按管线中的 HistoryCompressPolicy 依次询问，采用第一个 triggered 的决策，
     * 由引擎统一执行配对修复、归档、替换与阶段钩子
     */
    public boolean applyHistoryCompress(HitlAgentSession session, HitlTurnContext turn) {
        if (turn == null) {
            turn = agent.createTurnContext(session);
        }
        HitlPipeline pipeline = turn.getPipeline();
        if (pipeline == null) {
            pipeline = agent.resolvePipeline(session);
            turn.setPipeline(pipeline);
        }
        List<HitlMessage> history = session.getMessageList();
        if (history == null || history.isEmpty()) {
            return false;
        }
        CompressDecision decision = decideHistoryCompress(session, turn, pipeline, history);
        if (decision == null) {
            return false;
        }
        List<HitlMessage> effectList = new ArrayList<>();
        if (decision.getMessageList() != null) {
            effectList.addAll(decision.getMessageList());
        }
        if (decision.getSummaryMessage() != null) {
            effectList.add(decision.getSummaryMessage());
        }
        // 引擎统一执行配对修复
        HitlHistoryCompactor.trimHeadUnpairedToolCalls(effectList);

        // 仅归档被丢弃的消息，保证 historyList + messageList 为完整会话历史且尽量不重复
        agent.archiveDiscardedHistory(session, history, effectList, turn);

        // 替换为压缩/截断后的消息列表
        session.setMessageList(new CopyOnWriteArrayList<>(effectList));

        // 压缩替换阶段钩子
        agent.fireMessageStage(session, turn, HitlMessageStage.HISTORY_COMPRESSED, null);
        return true;
    }

    /**
     * 依次询问启用的压缩策略，返回首个 triggered 的决策；无命中返回 null
     */
    protected CompressDecision decideHistoryCompress(HitlAgentSession session, HitlTurnContext turn,
                                                     HitlPipeline pipeline, List<HitlMessage> history) {
        for (HistoryCompressPolicy policy : pipeline.historyCompressPolicies()) {
            if (!HitlPluginSupport.isEnabled(policy, session)) {
                continue;
            }
            CompressDecision current;
            try {
                current = policy.decide(turn, history);
            } catch (Throwable e) {
                HitlPluginSupport.handleOrThrow("decide", policy, e);
                continue;
            }
            if (current != null && current.isTriggered()) {
                return current;
            }
        }
        return null;
    }

    /**
     * 归档被丢弃的历史消息：将原列表中未保留在新列表中的消息（按对象身份判定）深拷贝追加到 session.historyList，
     * 保证 historyList + messageList 组成完整会话历史，且后续仍保留在 messageList 中的消息不会重复归档；
     * 控制面 enableKeepHistoryList=false 时不归档
     *
     * @param session    会话
     * @param beforeList 归档前的消息列表
     * @param afterList  归档后的消息列表（其中的消息不归档）
     * @param turn       本轮推理上下文，可为 null
     * @return 本次归档的消息副本列表
     */
    public List<HitlMessage> archiveDiscardedHistory(HitlAgentSession session,
                                                     List<HitlMessage> beforeList,
                                                     List<HitlMessage> afterList,
                                                     HitlTurnContext turn) {
        List<HitlMessage> archived = new ArrayList<>();
        if (session == null || beforeList == null || beforeList.isEmpty()) {
            return archived;
        }
        HitlAgentContext ctx = session.getContext();
        if (ctx != null && !ctx.isEnableKeepHistoryList()) {
            // 控制面关闭保留历史归档：直接丢弃被替换的消息，避免深拷贝与常驻内存增长
            return archived;
        }
        if (turn == null) {
            turn = agent.createTurnContext(session);
        }
        Map<HitlMessage, Boolean> keptMap = new IdentityHashMap<>();
        if (afterList != null) {
            for (HitlMessage item : afterList) {
                if (item != null) {
                    keptMap.put(item, Boolean.TRUE);
                }
            }
        }
        for (HitlMessage item : beforeList) {
            if (item == null || keptMap.containsKey(item)) {
                continue;
            }
            HitlMessage copy = agent.copyMessage(session, item);
            if (copy != null) {
                archived.add(copy);
            }
        }
        if (!archived.isEmpty()) {
            session.historyList().addAll(archived);
            for (HitlMessage item : archived) {
                agent.fireMessageStage(session, turn, HitlMessageStage.HISTORY_ARCHIVED, item);
            }
        }
        return archived;
    }
}
