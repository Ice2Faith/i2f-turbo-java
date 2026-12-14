package i2f.ai.std.agent.hitl;

import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.agent.hitl.tool.HitlToolPreCalledResult;
import i2f.ai.std.agent.hitl.tool.impl.AnyTagAllowHitlToolCallApprovalStrategy;
import i2f.ai.std.agent.hitl.tools.DynamicToolLoaderTools;
import i2f.ai.std.agent.hitl.tools.RagEmbeddingCache;
import i2f.ai.std.agent.hitl.tools.RecycleTools;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.rag.RagEmbedding;
import i2f.ai.std.rag.RagTools;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.rag.data.RagSearchResultItem;
import i2f.ai.std.rag.impl.InMemoryRagEmbeddingStore;
import i2f.ai.std.skill.SkillDefinition;
import i2f.ai.std.skill.SkillsHelper;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolCallContextHolder;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.ToolRawHelper;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.schema.JsonSchema;
import i2f.ai.std.tool.schema.data.FunctionJsonSchema;
import i2f.ai.std.tool.schema.method.JsonSchemaMethod;
import i2f.ai.std.tool.schema.method.JsonSchemaParameter;
import i2f.invokable.method.IMethod;
import i2f.mutator.BaseMutator;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import i2f.typeof.token.TypeToken;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * @author Ice2Faith
 * @date 2026/12/7 10:00
 * @desc
 */
@Data
@NoArgsConstructor
public class HitlAgent implements BaseMutator<HitlAgent> {
    protected AiModel model;
    protected ToolManager toolManager;
    protected RagWorker ragWorker;
    protected SkillsTools skillsTools;
    protected IJsonSerializer jsonSerializer = new Json2Serializer();
    protected ExecutorService toolPool = createPool(Runtime.getRuntime().availableProcessors() * 2 + 2,
            Runtime.getRuntime().availableProcessors() * 4 + 2,
            512);
    protected RagEmbeddingCache embeddingCache = new RagEmbeddingCache("dynamic-recommend").run();

    public static ExecutorService createPool(int coreSize, int maxSize, int queueSize) {
        return new ThreadPoolExecutor(coreSize, maxSize,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueSize),
                Executors.defaultThreadFactory(),
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    public HitlAgentResponse infer(HitlRequest request, HitlAgentContext _ctx) {
        HitlAgentContext ctx = _ctx == null ? new HitlAgentContext() : _ctx;

        // 填充上下文的回收映射
        prefillContextRecycleMap(ctx);

        HitlAgentResponse ret = new HitlAgentResponse();
        ret.setContext(ctx);
        ret.setMessageList(new CopyOnWriteArrayList<>(request.getMessageList()));
        ret.setToolList(new CopyOnWriteArrayList<>());

        AiRequest modelReq = new AiRequest();
        modelReq.setMessageList(new CopyOnWriteArrayList<>());
        modelReq.setToolList(new CopyOnWriteArrayList<>());

        // 注入工具调用线程上下文
        prefillToolCallContextHolder(request, ctx, modelReq, ret);

        // 消息转换
        List<HitlMessage> hitlMessageList = request.getMessageList();

        // 过滤消息

        // 装载消息
        for (HitlMessage item : hitlMessageList) {
            AiMessage msg = item.toAiMessage();
            if (msg == null) {
                continue;
            }
            modelReq.getMessageList().add(msg);
        }

        // 注入技能
        if (ctx.isEnableSkills()
                && ctx.isEnableTools()
                && skillsTools != null) {
            // 技能推荐
            recommendSkills(modelReq, request, ctx);

            String content = SkillsHelper.convertSkillDefinitionsAsSystemPrompt(skillsTools.getSkillDefinitions());
            if (content != null && !content.isEmpty()) {
                modelReq.getMessageList().add(0, new SystemMessage(content));
            }

        }


        // 工具转换
        List<ToolDefinition> tools = new ArrayList<>();
        if (ctx.isEnableTools()) {
            if (toolManager != null) {
                tools.addAll(toolManager.listTools());
            }

            // 过滤工具
            filterTools(tools, request, ctx);
            if (ctx.isEnableLruTools()) {
                modelReq.getMessageList().add(0, new SystemMessage(DynamicToolLoaderTools.SYSTEM_PROMPT));
            }

            // 装载工具
            for (ToolDefinition tool : tools) {
                modelReq.getToolList().add(tool);
            }
        }


        // 主动 RAG 内容检索
        if (ctx.isEnableRags()
                && ctx.isEnablePositiveRag()
                && ragWorker != null) {

            // 获取最后一条消息（且是用户消息）进行主动 RAG 检索
            HitlMessage lastMsg = null;
            int size = hitlMessageList.size();
            for (int i = size - 1; i > 0; i--) {
                HitlMessage item = hitlMessageList.get(i);
                if (Arrays.asList(HitlMessage.Type.stdTypes).contains(item.getType())) {
                    lastMsg = item;
                    break;
                }
            }

            if (lastMsg != null) {
                RagTools rag = new RagTools(ragWorker);
                String text = lastMsg.toAiMessage().text();

                RagTools.RagSearchResult result = rag.rag_search(text, ctx.getPositiveRagCount());
                List<RagSearchResultItem> results = result.getResults();
                if (results != null && !results.isEmpty()) {
                    modelReq.getMessageList().add(new UserMessage("search relative documents: \n\n" + jsonSerializer.serialize(result)));
                }
            }
        }


        // 处理工具调用，约定 HITL 是审批工具调用之后，下一轮在进行前置的工具调用
        callTools(request, ctx, ret, modelReq);

        // 回收工具调用相关上下文
        recycleToolMessage(modelReq, ctx);

        // system 消息合并置顶
        mergeTopSystemMessage(modelReq.getMessageList(), ctx);

        // 调用 LLM 推理
        ret.getToolList().addAll(modelReq.getToolList());

        // 结构化输出时，额外注入结果工具
        ToolRawDefinition structureResultTool = ctx.getStructureResultTool();
        if (structureResultTool != null) {
            modelReq.getToolList().add(structureResultTool);
        }
        AssistantMessage resp = model.generate(modelReq);

        // 转换结果
        modelReq.getMessageList().add(resp);
        ret.getMessageList().add(HitlMessage.fromAiMessage(resp));

        // 直接返回，保留当前状态
        // 不处理工具调用，因为这里是 HITL
        // 仅进行运行上下文的状态重置
        ret.getContext().setToolPreCalledResultList(null);
        ret.getContext().setToolCallApprovalList(null);

        return ret;
    }

    public HitlAgentResponse generate(HitlRequest request, HitlAgentContext _ctx) {
        HitlRequest req = request;
        HitlAgentContext ctx = _ctx == null ? new HitlAgentContext() : _ctx;

        HitlAgentResponse resp = new HitlAgentResponse();
        resp.setMessageList(request.getMessageList());
        resp.setContext(ctx);
        resp.setToolList(new ArrayList<>());
        resp.setRunStatus(HitlAgentResponse.RunStatus.finish);

        while (true) {
            // 外部中断线程，退出
            if (Thread.currentThread().isInterrupted()) {
                resp.setRunStatus(HitlAgentResponse.RunStatus.interrupted);
                break;
            }

            // 推理次数达到限制，退出
            if (ctx.getMaxInferCount() >= 0
                    && ctx.getCurrentInferCount() >= ctx.getMaxInferCount()) {
                resp.setRunStatus(HitlAgentResponse.RunStatus.limited);
                break;
            }

            // 如果工具调用次数超限，退出
            if (ctx.getMaxToolCallCount() >= 0
                    && ctx.getCurrentToolCallCount() >= ctx.getMaxToolCallCount()) {
                resp.setRunStatus(HitlAgentResponse.RunStatus.limited);
                break;
            }

            // 增加推理次数
            ctx.setCurrentInferCount(ctx.getCurrentInferCount() + 1);

            // 开始推理
            resp = infer(req, ctx);

            // 准备下一次循环的上下文
            req = new HitlRequest();
            req.setMessageList(new ArrayList<>(resp.getMessageList()));
            ctx = resp.getContext();

            // 如果工具调用次数超限，退出
            if (ctx.getMaxToolCallCount() >= 0
                    && ctx.getCurrentToolCallCount() >= ctx.getMaxToolCallCount()) {
                resp.setRunStatus(HitlAgentResponse.RunStatus.limited);
                break;
            }


            HitlMessage last = resp.last();
            AiMessage msg = last.toAiMessage();


            // 拦截上下文压缩的结果，然后进行结果通知退出
            if (resolvedSummaryResult(req)) {
                HitlAgentResponse nextResp = new HitlAgentResponse();
                nextResp.setMessageList(req.getMessageList());
                nextResp.setContext(ctx);
                nextResp.setRunStatus(HitlAgentResponse.RunStatus.summary_done);
                nextResp.setToolList(resp.getToolList());
                resp = nextResp;
                break;
            }


            boolean hasCompressed = false;
            // 上下文压缩与截断，需要截断或压缩，则继续循环
            if (truncateOrCompressMessageList(req, ctx)) {
                HitlAgentResponse nextResp = new HitlAgentResponse();
                nextResp.setMessageList(req.getMessageList());
                nextResp.setContext(ctx);
                nextResp.setRunStatus(resp.getRunStatus());
                nextResp.setToolList(resp.getToolList());
                resp = nextResp;

                hasCompressed = true;
            }

            // 处理工具调用授权
            if (msg instanceof AssistantMessage) {
                AssistantMessage assistantMsg = (AssistantMessage) msg;
                List<ToolCallRequest> toolCalls = assistantMsg.getToolCallRequestList();
                if (toolCalls != null && !toolCalls.isEmpty()) {
                    // 进行审批钩子判断
                    boolean needApproval = onToolCallsApproval(toolCalls, ctx);
                    if (needApproval) {
                        // 设置状态为待审批，然后退出循环
                        resp.setRunStatus(HitlAgentResponse.RunStatus.approval);
                        break;
                    }
                }
            }

            if (hasCompressed) {
                // 如果发生了压缩截断，但是没有工具审批，则继续循环
                continue;
            }

            boolean isFinish = false;

            // 检查是否已经完成，完成则退出
            if (msg instanceof AssistantMessage) {
                AssistantMessage assistantMsg = (AssistantMessage) msg;
                List<ToolCallRequest> toolCalls = assistantMsg.getToolCallRequestList();
                if (toolCalls == null || toolCalls.isEmpty()) {
                    isFinish = true;
                }
            }

            // 检查是否需要结构化输出
            if (isFinish && handleStructureResult(req, ctx)) {
                HitlAgentResponse nextResp = new HitlAgentResponse();
                nextResp.setMessageList(req.getMessageList());
                nextResp.setContext(ctx);
                nextResp.setRunStatus(resp.getRunStatus());
                nextResp.setToolList(resp.getToolList());
                resp = nextResp;
                continue;
            }

            if (isFinish) {
                resp.setRunStatus(HitlAgentResponse.RunStatus.finish);
                break;
            }

        }
        return resp;
    }

    public HitlAgentResponse prepare(HitlRequest request, HitlAgentContext _ctx) {
        HitlRequest req = request;
        HitlAgentContext ctx = _ctx == null ? new HitlAgentContext() : _ctx;

        HitlAgentResponse resp = new HitlAgentResponse();
        resp.setMessageList(request.getMessageList());
        resp.setContext(ctx);
        resp.setToolList(new ArrayList<>());
        resp.setRunStatus(HitlAgentResponse.RunStatus.finish);

        return resp;
    }

    public HitlAgentResponse next(HitlAgentResponse resp, HitlRequest appendable) {
        HitlRequest req = new HitlRequest();
        req.setMessageList(new ArrayList<>(resp.getMessageList()));
        if (appendable != null) {
            List<HitlMessage> appendList = appendable.getMessageList();
            if (appendList != null) {
                req.getMessageList().addAll(appendList);
            }
        }
        HitlAgentContext ctx = resp.getContext();

        return generate(req, ctx);
    }

    public boolean handleStructureResult(HitlRequest request, HitlAgentContext ctx) {
        if (!ctx.isEnableStructureResult()) {
            return false;
        }
        HitlStructureResult result = ctx.getStructureResult();
        if (result != null) {
            return false;
        }
        Class<?> resultType = ctx.getStructureResultType();
        if (resultType == null) {
            return false;
        }
        ToolRawDefinition resultTool = ctx.getStructureResultTool();
        if (resultTool != null) {
            // 判断类型是否正确，不正确则需要重建工具
            IMethod bindMethod = resultTool.getBindMethod();
            if (!resultType.equals(bindMethod.getParameterTypes()[0])) {
                resultTool = null;
            }
        }
        if (resultTool == null) {
            resultTool = makeStructureResultTool(null, null, resultType, args -> {
                HitlStructureResult res = new HitlStructureResult();
                res.setData(args[0]);
                res.setSuccess(args[1] == null ? false : (Boolean) args[1]);
                res.setMessage((String) args[2]);
                ctx.setStructureResult(res);
            });
        }

        ctx.setStructureResultTool(resultTool);

        String content = "please call tool `" + resultTool.getName() + "` to store final result.";
        request.getMessageList().add(HitlMessage.fromAiMessage(new UserMessage(content)));

        return true;
    }

    public static ToolRawDefinition makeStructureResultTool(String _name, String _description, Class<?> resultType, Consumer<Object[]> resultConsumer) {
        String name = ((_name == null || _name.isEmpty()) ? "result_store" : _name) + "_" + UUID.randomUUID().toString().replace("-", "").toLowerCase();
        String description = (_description == null || _description.isEmpty()) ? "store result" : _description;
        JsonSchemaMethod method = new JsonSchemaMethod().toMutator()
                .apply(e -> {
                    e.setName(name);
                    e.setDescription(description + "\n Note: Save the result even if retrieval fails.");
                    e.addParameter(new JsonSchemaParameter().toMutator()
                            .apply(t -> {
                                t.setName("data");
                                t.setDescription("result object if success is true");
                                t.setRequired(false);
                                t.setType(resultType);
                            })
                            .done());
                    e.addParameter(new JsonSchemaParameter().toMutator()
                            .apply(t -> {
                                t.setName("success");
                                t.setDescription("got result state");
                                t.setRequired(true);
                                t.setType(Boolean.class);
                            })
                            .done());
                    e.addParameter(new JsonSchemaParameter().toMutator()
                            .apply(t -> {
                                t.setName("message");
                                t.setDescription("got result error message if when success is false");
                                t.setRequired(false);
                                t.setType(String.class);
                            })
                            .done());
                }).done();
        List<String> parameterNames = new ArrayList<>();
        FunctionJsonSchema schema = JsonSchema.getFunctionJsonSchema(null, method, parameterNames);

        ToolRawDefinition def = new ToolRawDefinition();
        def.setJsonSchema(schema);
        def.setName(schema.getName());
        def.setDescription(schema.getDescription());
        def.setParameterNames(parameterNames);
        def.setTags(new HashSet<>(Collections.singletonList(AiTags.AUTO_VALUE)));

        IMethod bindMethod = new IMethod() {

            @Override
            public Object invoke(Object ivkObj, Object... args) throws Throwable {
                resultConsumer.accept(args);
                return "result has stored.";
            }

            @Override
            public String getName() {
                return method.getName();
            }

            @Override
            public Class<?> getDeclaringClass() {
                return IMethod.class;
            }

            @Override
            public int getModifiers() {
                return Modifier.PUBLIC | Modifier.STATIC;
            }

            @Override
            public Class<?> getReturnType() {
                return String.class;
            }

            @Override
            public Class<?>[] getParameterTypes() {
                List<JsonSchemaParameter> parameters = method.getParameters();
                Class<?>[] ret = new Class[parameters.size()];
                for (int i = 0; i < parameters.size(); i++) {
                    JsonSchemaParameter parameter = parameters.get(i);
                    Type type = parameter.getType();
                    ret[i] = TypeToken.rawType(type);
                }
                return ret;
            }
        };

        def.setBindTarget(null);
        def.setBindClass(bindMethod.getDeclaringClass());
        def.setBindMethod(bindMethod);

        return def;
    }

    protected boolean onToolCallsApproval(List<ToolCallRequest> toolCalls, HitlAgentContext ctx) {
        // 授权，这里根据实际情况，选择拒绝授权
        // 或者，直接通过tag配置权限，存在需要授权的情况，直接退出返回
        // 授权之后，下次再次调用继续
        ctx.setToolCallApprovalList(new ArrayList<>());

        HitlToolCallApprovalStrategy approvalStrategy = getToolCallApprovalStrategy(ctx);

        Map<String, ToolDefinition> tools = new HashMap<>();
        if (toolManager != null) {
            List<ToolDefinition> list = toolManager.listTools();
            for (ToolDefinition def : list) {
                tools.put(def.getName(), def);
            }
        }

        boolean requireApproval = false;
        for (ToolCallRequest toolCall : toolCalls) {
            ToolDefinition def = tools.get(toolCall.getName());
            boolean needApproval = approvalStrategy.needApproval(toolCall, def, ctx);

            if (needApproval) {
                requireApproval = true;
            }

            HitlToolCallApproval approval = new HitlToolCallApproval();
            approval.setId(toolCall.getId());
            approval.setReject(needApproval); // 需要审批，默认就拒绝
            approval.setRejectReason(null);
            ctx.getToolCallApprovalList().add(approval);
        }

        return requireApproval;
    }

    private static HitlToolCallApprovalStrategy DEFAULT_APPROVAL_STRATEGY = new AnyTagAllowHitlToolCallApprovalStrategy(Collections.singletonList(AiTags.AUTO_VALUE));

    protected HitlToolCallApprovalStrategy getToolCallApprovalStrategy(HitlAgentContext ctx) {
        HitlToolCallApprovalStrategy approvalStrategy = ctx.getToolCallApprovalStrategy();
        if (approvalStrategy == null) {
            approvalStrategy = DEFAULT_APPROVAL_STRATEGY;
        }
        return approvalStrategy;
    }

    protected List<String> recommendSkills(AiRequest modelReq, HitlRequest request, HitlAgentContext ctx) {
        List<String> recommendNames = new ArrayList<>();
        if (!ctx.isEnableSkills()) {
            return recommendNames;
        }
        if (skillsTools == null) {
            return recommendNames;
        }
        if (!ctx.isEnableSkillRecommend()) {
            return recommendNames;
        }
        if (ragWorker == null) {
            return recommendNames;
        }
        if (ragWorker.getModel() == null) {
            return recommendNames;
        }

        HitlMessage lastUserMsg = null;
        // 获取最后一条消息
        int size = request.getMessageList().size();
        for (int i = size - 1; i > 0; i--) {
            HitlMessage item = request.getMessageList().get(i);
            if (HitlMessage.Type.user.equals(item.getType())) {
                lastUserMsg = item;
            }
            break;
        }

        if (lastUserMsg == null) {
            return recommendNames;
        }

        List<SkillDefinition> skills = skillsTools.getSkillDefinitions();
        InMemoryRagEmbeddingStore store = new InMemoryRagEmbeddingStore();

        Map<String, SkillDefinition> skillMap = new HashMap<>();
        for (SkillDefinition tool : skills) {
            List<String> tags = new ArrayList<>();
            if (tool.getTags() != null) {
                tags.addAll(tool.getTags());
            }
            String text = tool.getName() + " (" + tags + ") " + " | " + tool.getDescription();
            RagEmbedding embedding = embeddingCache.embed(ragWorker.getModel(), text);
            store.store(embedding);
            skillMap.put(embedding.getId(), tool);
        }

        StringBuilder builder = new StringBuilder();
        builder.append("# 技能推荐\n");
        builder.append("\n");

        RagEmbedding embedding = ragWorker.getModel().embed(lastUserMsg.toAiMessage().text());
        List<RagEmbedding> list = store.similar(embedding, ctx.getSkillRecommendCount());
        for (RagEmbedding item : list) {
            SkillDefinition def = skillMap.get(item.getId());

            builder.append("- 技能名称：").append(def.getName()).append("\n");
            builder.append("\t- 技能描述：").append(def.getDescription()).append("\n");

            if (!recommendNames.contains(def.getName())) {
                recommendNames.add(def.getName());
            }
        }

        modelReq.getMessageList().add(0, new SystemMessage(builder.toString()));

        return recommendNames;
    }


    protected void filterTools(List<ToolDefinition> tools, HitlRequest request, HitlAgentContext ctx) {
        if (!ctx.isEnableLruTools()) {
            return;
        }
        if (ctx.getLruToolNames() == null) {
            ctx.setLruToolNames(new ArrayList<>());
        }

        LinkedList<String> keepNames = new LinkedList<>();

        // 工具推荐
        List<String> recommendNames = recommendTools(tools, request, ctx);

        // 先添加固定的前几个LRU高频工具
        int keepHeadCount = (int) Math.max(3, ctx.getMaxLruToolsCount() * 0.25);
        int count = 0;
        for (String name : ctx.getLruToolNames()) {
            if (!keepNames.contains(name)) {
                keepNames.add(name);
                count++;
            }
            if (count >= keepHeadCount) {
                break;
            }
        }

        // 再添加推荐的工具
        for (String name : recommendNames) {
            if (!keepNames.contains(name)) {
                keepNames.add(name);
            }
        }

        // 最后添加剩下的LRU低频工具
        for (String name : ctx.getLruToolNames()) {
            if (!keepNames.contains(name)) {
                keepNames.add(name);
            }
        }


        // 移除淘汰工具
        while (keepNames.size() > ctx.getMaxLruToolsCount()) {
            keepNames.removeLast();
        }

        // 回填工具
        List<ToolDefinition> restoreTools = tools.stream().filter(tool -> {
            // 保留的LRU工具
            if (keepNames.contains(tool.getName())) {
                return true;
            }

            // 核心框架工具固定追加
            if (ctx.isEnableLruTools()) {
                Set<String> toolsNames = DynamicToolLoaderTools.toolNames();
                for (String item : toolsNames) {
                    if (tool.getName().endsWith(item)) {
                        return true;
                    }
                }
            }

            if (ctx.isEnableSkills()) {
                List<String> toolsNames = Arrays.asList(SkillsTools.SKILL_SEARCH,
                        SkillsTools.GET_SKILL_DOCUMENT,
                        SkillsTools.GET_SKILL_RESOURCE,
                        SkillsTools.RUN_SKILL_SCRIPT);
                for (String item : toolsNames) {
                    if (tool.getName().endsWith(item)) {
                        return true;
                    }
                }
            }

            if (ctx.isEnableRags()) {
                List<String> toolsNames = Arrays.asList(RagTools.RAG_SEARCH,
                        RagTools.RAG_NEARBY);
                for (String item : toolsNames) {
                    if (tool.getName().endsWith(item)) {
                        return true;
                    }
                }
            }

            if (ctx.isEnableRecycleToolArgument()
                    || ctx.isEnableRecycleToolMessage()) {
                Set<String> toolsNames = RecycleTools.toolNames();
                for (String item : toolsNames) {
                    if (tool.getName().endsWith(item)) {
                        return true;
                    }
                }
            }

            return false;
        }).collect(Collectors.toList());


        ctx.getLruToolNames().clear();
        ctx.getLruToolNames().addAll(keepNames);
        tools.clear();
        tools.addAll(restoreTools);

    }

    private List<String> recommendTools(List<ToolDefinition> tools, HitlRequest request, HitlAgentContext ctx) {
        List<String> recommendNames = new ArrayList<>();
        if (!ctx.isEnableLruToolRecommend()) {
            return recommendNames;
        }
        if (ragWorker == null) {
            return recommendNames;
        }
        if (ragWorker.getModel() == null) {
            return recommendNames;
        }

        HitlMessage lastUserMsg = null;
        // 获取最后一条消息
        int size = request.getMessageList().size();
        for (int i = size - 1; i > 0; i--) {
            HitlMessage item = request.getMessageList().get(i);
            if (HitlMessage.Type.user.equals(item.getType())) {
                lastUserMsg = item;
            }
            break;
        }

        // 只有最后一条消息是用户消息，才进行工具推荐
        if (lastUserMsg == null) {
            return recommendNames;
        }


        InMemoryRagEmbeddingStore store = new InMemoryRagEmbeddingStore();

        Map<String, ToolDefinition> toolMap = new HashMap<>();
        for (ToolDefinition tool : tools) {
            List<String> tags = new ArrayList<>();
            if (tool.getTags() != null) {
                tags.addAll(tool.getTags());
            }
            String text = tool.getName() + " (" + tags + ") " + " | " + tool.getDescription();
            RagEmbedding embedding = embeddingCache.embed(ragWorker.getModel(), text);
            store.store(embedding);
            toolMap.put(embedding.getId(), tool);
        }

        RagEmbedding embedding = ragWorker.getModel().embed(lastUserMsg.toAiMessage().text());
        List<RagEmbedding> list = store.similar(embedding, ctx.getLruToolRecommendCount());
        for (RagEmbedding item : list) {
            ToolDefinition def = toolMap.get(item.getId());
            if (!recommendNames.contains(def.getName())) {
                recommendNames.add(def.getName());
            }
        }


        return recommendNames;
    }


    protected boolean truncateOrCompressMessageList(HitlRequest req, HitlAgentContext ctx) {
        if (!ctx.isEnableTruncateHistory()) {
            return false;
        }
        // 获取标准类型的数量
        int lastEffectIdx = -1;
        List<HitlMessage> effectList = new ArrayList<>();
        int effectCount = 0;
        int size = req.getMessageList().size();
        for (int i = size - 1; i > 0; i--) {
            HitlMessage item = req.getMessageList().get(i);
            lastEffectIdx = i;

            effectList.add(0, item);
            if (Arrays.asList(HitlMessage.Type.stdTypes).contains(item.getType())) {
                effectCount++;
            }
            if (effectCount >= ctx.getMaxHistoryCount()) {
                break;
            }
        }

        if (effectCount < ctx.getMaxHistoryCount()) {
            // 未达到上限，不做任何处理
            return false;
        }

        // 第一条用户消息
        int firstUserMsgIdx = -1;
        int firstSystemMsgIdx = -1;
        for (int i = 0; i < size; i++) {
            HitlMessage item = req.getMessageList().get(i);
            if (firstUserMsgIdx < 0) {
                if (HitlMessage.Type.user.equals(item.getType())) {
                    firstUserMsgIdx = i;
                }
            }
            if (firstSystemMsgIdx < 0) {
                if (HitlMessage.Type.system.equals(item.getType())) {
                    firstSystemMsgIdx = i;
                }
            }
        }

        // 最后一条用户消息
        int lastUserMsgIdx = -1;
        for (int i = size - 1; i > 0; i--) {
            HitlMessage item = req.getMessageList().get(i);
            if (HitlMessage.Type.user.equals(item.getType())) {
                lastUserMsgIdx = i;
                break;
            }
        }

        // 为了保持tool_calls/tool的配对，这里截断得到的 effectList
        // 如果一开头就是 tool 消息，那就是没用的，直接移除掉
        int trimHeadCount = trimHeadUnpairedToolCalls(effectList);

        // 上下文长度处理
        if (ctx.isEnableSummaryHistory()) {
            // 会话总结模式

            // 需要额外移除一个位置来使用
            if (trimHeadCount < 1) {
                removeEffectHeadMessage(effectList, 1);
            }

            // 如果最后一条有效消息是工具调用，则需要移除工具调用，保证配对
            int summSize = effectList.size();
            for (int i = summSize - 1; i > 0; i--) {
                HitlMessage item = effectList.get(i);
                if (Arrays.asList(HitlMessage.Type.stdTypes).contains(item.getType())) {
                    if (HitlMessage.Type.assistant.equals(item.getType())) {
                        AssistantMessage callMsg = (AssistantMessage) item.toAiMessage();
                        callMsg.setToolCallRequestList(null);
                    }
                    break;
                }
            }

            // 添加一条会话总结的消息
            HitlMessage summaryMsg = HitlMessage.fromSummary(true);
            effectList.add(summaryMsg);
        } else {
            // 截断模式
            // 保留第一条用户消息(任务总目标)、系统消息（角色设定），最后一条用户消息（最后指令）
            List<HitlMessage> replaceMsgList = new ArrayList<>();
            if (firstSystemMsgIdx >= 0
                    && firstSystemMsgIdx < lastEffectIdx) {
                replaceMsgList.add(req.getMessageList().get(firstSystemMsgIdx));
            }
            if (firstUserMsgIdx >= 0
                    && firstUserMsgIdx < lastEffectIdx) {
                replaceMsgList.add(req.getMessageList().get(firstUserMsgIdx));
            }
            if (lastUserMsgIdx >= 0
                    && lastUserMsgIdx != firstUserMsgIdx
                    && lastUserMsgIdx < lastEffectIdx) {
                replaceMsgList.add(req.getMessageList().get(lastUserMsgIdx));
            }

            // 需要额外移除替换个数位置来使用
            if (trimHeadCount < replaceMsgList.size()) {
                removeEffectHeadMessage(effectList, replaceMsgList.size() - trimHeadCount);
            }

            for (int i = replaceMsgList.size() - 1; i > 0; i--) {
                effectList.add(0, replaceMsgList.get(i));
            }
        }

        // 替换为截断的消息列表
        req.setMessageList(effectList);

        return true;
    }

    protected boolean resolvedSummaryResult(HitlRequest req) {
        // 上下文总结下的下一轮次消息组装
        boolean isSummary = false;
        for (HitlMessage item : req.getMessageList()) {
            if (HitlMessage.Type.summary.equals(item.getType())) {
                isSummary = true;
                break;
            }
        }

        if (isSummary) {
            int size = req.getMessageList().size();

            // 最后一条助手消息
            int lastAssitantMsgIdx = -1;
            for (int i = size - 1; i > 0; i--) {
                HitlMessage item = req.getMessageList().get(i);
                if (HitlMessage.Type.assistant.equals(item.getType())) {
                    lastAssitantMsgIdx = i;
                    break;
                }
            }

            if (lastAssitantMsgIdx >= 0) {

                HitlMessage lastMsg = req.getMessageList().get(lastAssitantMsgIdx);
                AssistantMessage assistMsg = (AssistantMessage) lastMsg.toAiMessage();

                List<ToolCallRequest> calls = assistMsg.getToolCallRequestList();
                if (calls != null && !calls.isEmpty()) {
                    isSummary = false;
                }
            }
        }

        if (isSummary) {
            int size = req.getMessageList().size();

            // 第一条用户消息
            int firstUserMsgIdx = -1;
            int firstSystemMsgIdx = -1;
            for (int i = 0; i < size; i++) {
                HitlMessage item = req.getMessageList().get(i);
                if (firstUserMsgIdx < 0) {
                    if (HitlMessage.Type.user.equals(item.getType())) {
                        firstUserMsgIdx = i;
                    }
                }
                if (firstSystemMsgIdx < 0) {
                    if (HitlMessage.Type.system.equals(item.getType())) {
                        firstSystemMsgIdx = i;
                    }
                }
            }

            // 最后一条用户消息
            int lastUserMsgIdx = -1;
            for (int i = size - 1; i > 0; i--) {
                HitlMessage item = req.getMessageList().get(i);
                if (HitlMessage.Type.user.equals(item.getType())) {
                    lastUserMsgIdx = i;
                    break;
                }

            }

            // 最后一条助手消息
            int lastAssitantMsgIdx = -1;
            for (int i = size - 1; i > 0; i--) {
                HitlMessage item = req.getMessageList().get(i);
                if (HitlMessage.Type.assistant.equals(item.getType())) {
                    lastAssitantMsgIdx = i;
                    break;
                }
            }

            List<HitlMessage> replaceMsgList = new ArrayList<>();
            if (firstSystemMsgIdx >= 0) {
                replaceMsgList.add(req.getMessageList().get(firstSystemMsgIdx));
            }
            if (firstUserMsgIdx >= 0) {
                replaceMsgList.add(req.getMessageList().get(firstUserMsgIdx));
            }
            if (lastUserMsgIdx >= 0
                    && lastUserMsgIdx != firstUserMsgIdx) {
                replaceMsgList.add(req.getMessageList().get(lastUserMsgIdx));
            }

            replaceMsgList.add(HitlMessage.fromAiMessage(new UserMessage("summary all.")));

            if (lastAssitantMsgIdx >= 0) {
                replaceMsgList.add(req.getMessageList().get(lastAssitantMsgIdx));
            }

            replaceMsgList.add(HitlMessage.fromAiMessage(new UserMessage("continue")));

            // 替换消息列表
            req.setMessageList(replaceMsgList);
            return true;
        }
        return false;
    }

    protected int trimHeadUnpairedToolCalls(List<HitlMessage> effectList) {
        int trimHeadCount = 0;
        int trimHeadIdx = -1;
        for (int i = 0; i < effectList.size(); i++) {
            HitlMessage item = effectList.get(i);
            if (Arrays.asList(HitlMessage.Type.stdTypes).contains(item.getType())) {
                if (HitlMessage.Type.tool.equals(item.getType())) {
                    trimHeadCount++;
                } else {
                    break;
                }
            }
            trimHeadIdx = i;
        }
        for (int i = 0; i < trimHeadIdx; i++) {
            effectList.remove(0);
        }
        return trimHeadCount;
    }

    protected void removeEffectHeadMessage(List<HitlMessage> effectList, int removeCount) {
        int index = -1;
        int count = 0;
        for (int i = 0; i < effectList.size(); i++) {
            HitlMessage item = effectList.get(i);
            if (Arrays.asList(HitlMessage.Type.stdTypes).contains(item.getType())) {
                count++;
                if (count >= removeCount) {
                    break;
                }
            }
            index = i;
        }
        for (int i = 0; i < index; i++) {
            effectList.remove(0);
        }
        trimHeadUnpairedToolCalls(effectList);
    }

    protected boolean mergeTopSystemMessage(List<AiMessage> messageList, HitlAgentContext ctx) {
        if (!ctx.isEnableMergeTopSystemMessage()) {
            return false;
        }
        List<AiMessage> replaceList = new ArrayList<>();
        List<AiMessage> systemList = new ArrayList<>();

        for (AiMessage item : messageList) {
            if (item instanceof SystemMessage) {
                systemList.add(item);
            } else {
                replaceList.add(item);
            }
        }

        if (systemList.isEmpty()) {
            return false;
        }

        StringBuilder builder = new StringBuilder();
        for (AiMessage item : systemList) {
            builder.append("<system_scope>\n")
                    .append(item.text()).append("\n")
                    .append("</system_scope>\n");
        }
        replaceList.add(0, new SystemMessage(builder.toString()));

        messageList.clear();
        messageList.addAll(replaceList);

        return true;
    }

    public static final String HOLDER_KEY_REQUEST = "request";
    public static final String HOLDER_KEY_CTX = "ctx";
    public static final String HOLDER_KEY_MODEL_REQ = "modelReq";
    public static final String HOLDER_KEY_RESP = "resp";

    protected void prefillToolCallContextHolder(HitlRequest request, HitlAgentContext ctx, AiRequest modelReq, HitlAgentResponse resp) {
        ToolCallContextHolder.put(HOLDER_KEY_REQUEST, request);
        ToolCallContextHolder.put(HOLDER_KEY_CTX, ctx);
        ToolCallContextHolder.put(HOLDER_KEY_MODEL_REQ, modelReq);
        ToolCallContextHolder.put(HOLDER_KEY_RESP, resp);
    }

    protected void prefillContextRecycleMap(HitlAgentContext ctx) {
        if (ctx.getRecycleMap() == null) {
            ctx.setRecycleMap(new ConcurrentHashMap<>());
        } else {
            Map<String, String> map = ctx.getRecycleMap();
            ctx.setRecycleMap(new ConcurrentHashMap<>());

            for (Map.Entry<String, String> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                if (entry.getValue() == null) {
                    continue;
                }
                ctx.getRecycleMap().put(entry.getKey(), entry.getValue());
            }

        }
    }

    protected void callTools(HitlRequest request, HitlAgentContext ctx, HitlAgentResponse ret,
                             AiRequest modelReq) {
        Map<String, ToolMessage> passedToolCallIdMap = new ConcurrentHashMap<>();
        AssistantMessage lastAssistantMsg = null;
        for (int i = modelReq.getMessageList().size() - 1; i >= 0; i--) {
            AiMessage msg = modelReq.getMessageList().get(i);
            if (msg instanceof AssistantMessage) {
                lastAssistantMsg = (AssistantMessage) msg;
                break;
            } else if (msg instanceof ToolMessage) {
                ToolMessage toolMsg = (ToolMessage) msg;
                passedToolCallIdMap.put(toolMsg.getId(), toolMsg);
            } else {
                // 其他任意类型消息，直接跳过
                break;
            }
        }

        if (lastAssistantMsg == null) {
            return;
        }

        // 设置动态工具加载容器
        List<ToolDefinition> loadedToolList = new CopyOnWriteArrayList<>();
        DynamicToolLoaderTools.setLoadedTools(loadedToolList);

        Set<String> prePassedCallIds = new HashSet<>(passedToolCallIdMap.keySet());

        AssistantMessage msg = lastAssistantMsg;
        List<ToolCallRequest> callList = msg.getToolCallRequestList();
        if (callList == null || callList.isEmpty()) {
            return;
        }
        CountDownLatch latch = new CountDownLatch(callList.size());
        for (ToolCallRequest callRequest : callList) {

            // 配合LRU工具
            if (ctx.isEnableLruTools()) {
                if (ctx.getLruToolNames() == null) {
                    ctx.setLruToolNames(new ArrayList<>());
                }

                // 处理结构化输出调用
                boolean isJumpLru = false;
                ToolRawDefinition structureResultTool = ctx.getStructureResultTool();
                if (structureResultTool != null) {
                    if (callRequest.getName().equals(structureResultTool.getName())) {
                        isJumpLru = true;
                    }
                }

                if (!isJumpLru) {
                    List<String> lruToolNames = ctx.getLruToolNames();
                    lruToolNames.remove(callRequest.getName());
                    lruToolNames.add(0, callRequest.getName());
                }
            }

            ctx.setCurrentToolCallCount(ctx.getCurrentToolCallCount() + 1);
            if (ctx.getMaxToolCallCount() >= 0
                    && ctx.getCurrentToolCallCount() >= ctx.getMaxToolCallCount()) {
                // 超过工具最大调用次数限制，直接拒绝
                if (ctx.getToolCallApprovalList() == null) {
                    ctx.setToolCallApprovalList(new ArrayList<>());
                }

                HitlToolCallApproval approval = new HitlToolCallApproval();
                approval.setId(callRequest.getId());
                approval.setReject(true);
                approval.setRejectReason("tool call count limited, please stop call, unless user un-limited");
                ctx.getToolCallApprovalList().add(approval);
            }

            Map<String, Object> contextMap = ToolCallContextHolder.copyOf();
            Runnable toolTask = () -> {
                try {
                    // 注入工具调用上下文
                    ToolCallContextHolder.replaceAs(contextMap);

                    String callId = callRequest.getId();

                    // 处理已经完成调用的工具调用，进行跳过
                    if (passedToolCallIdMap.containsKey(callId)) {
                        return;
                    }

                    // 工具调用结果
                    Object callRet = null;
                    try {
                        // 判断工具调用授权
                        List<HitlToolCallApproval> callApprovalList = ctx.getToolCallApprovalList();
                        if (callApprovalList != null && !callApprovalList.isEmpty()) {
                            for (HitlToolCallApproval approval : callApprovalList) {
                                if (callId.equals(approval.getId())) {
                                    if (approval.isReject()) {
                                        String rejectReason = approval.getRejectReason();
                                        if (rejectReason == null || rejectReason.isEmpty()) {
                                            rejectReason = "";
                                        } else {
                                            rejectReason = ", reason is : " + rejectReason;
                                        }
                                        throw new IllegalStateException("user reject tool execute" + rejectReason);
                                    }
                                }
                            }
                        }

                        // 前置处理外部完成工具调用
                        boolean resolved = false;
                        List<HitlToolPreCalledResult> preCalledResultList = ctx.getToolPreCalledResultList();
                        if (preCalledResultList != null && !preCalledResultList.isEmpty()) {
                            for (HitlToolPreCalledResult preResult : preCalledResultList) {
                                if (callId.equals(preResult.getId())) {
                                    callRet = preResult.getContent();
                                    resolved = true;
                                }
                            }
                        }

                        // 处理结构化输出调用
                        ToolRawDefinition structureResultTool = ctx.getStructureResultTool();
                        if (structureResultTool != null) {
                            if (callRequest.getName().equals(structureResultTool.getName())) {
                                Map<String, Object> callParams = jsonSerializer.deserializeAsMap(callRequest.getArguments());
                                callRet = ToolRawHelper.invokeTool(structureResultTool, callParams);
                                resolved = true;
                            }
                        }

                        // 内部代理进行工具调用
                        if (!resolved) {
                            if (!ctx.isEnableTools() || toolManager == null) {
                                throw new IllegalStateException("current not enabled tool execute environment!");
                            }
                            if (!toolManager.support(callRequest)) {
                                throw new IllegalArgumentException("cannot found tool definition: " + callRequest.getName());
                            }
                            callRet = toolManager.callTool(callRequest);
                        }

                    } catch (Throwable e) {
                        callRet = "call tool error! " + e.getClass() + ": " + e.getMessage();
                        // logging
                    }

                    // 转换结果为字符串
                    if (callRet instanceof CharSequence) {
                        callRet = String.valueOf(callRet);
                    } else {
                        callRet = jsonSerializer.serialize(callRet);
                    }

                    // 添加工具调用结果
                    ToolMessage toolMsg = new ToolMessage().toMutator()
                            .set(u -> u::setId, callId)
                            .set(u -> u::setText, String.valueOf(callRet))
                            .set(u -> u::setRequest, callRequest)
                            .set(u -> u::setRawMessage, null)
                            .done();

                    passedToolCallIdMap.put(toolMsg.getId(), toolMsg);
                } catch (Throwable e) {
                    // logging
                } finally {
                    ToolCallContextHolder.clear();
                    latch.countDown();
                }
            };

            if (ctx.isEnableParallelToolCalls()) {
                toolPool.submit(toolTask);
            } else {
                toolTask.run();
            }
        }

        try {
            latch.await(ctx.getToolCallMaxWaitTimeoutSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("thread interrupted!");
        }

        // 回填调用加载的工具，维护LRU列表
        if (ctx.isEnableLruTools()) {
            if (ctx.getLruToolNames() == null) {
                ctx.setLruToolNames(new ArrayList<>());
            }
            List<String> names = ctx.getLruToolNames();
            for (ToolDefinition tool : loadedToolList) {
                names.remove(tool.getName());
                names.add(0, tool.getName());
            }
        }

        // 处理工具调用超时的结果
        for (ToolCallRequest call : callList) {
            String callId = call.getId();
            ToolMessage toolMsg = passedToolCallIdMap.get(callId);
            // 没有就是超时了
            if (toolMsg == null) {
                String callRet = "[warn] tool execute timeout!";
                toolMsg = new ToolMessage().toMutator()
                        .set(u -> u::setId, callId)
                        .set(u -> u::setText, callRet)
                        .set(u -> u::setRequest, call)
                        .set(u -> u::setRawMessage, null)
                        .done();

                passedToolCallIdMap.put(toolMsg.getId(), toolMsg);
            }
        }

        if (ctx.isEnableAlignToolCallResultOrder()) {
            // 如果需要对齐工具调用顺序，则需要额外的处理

            // 移除可能存在的预先进入的工具结果
            if (true) {
                Iterator<AiMessage> iterator = modelReq.getMessageList().iterator();
                while (iterator.hasNext()) {
                    AiMessage item = iterator.next();
                    if (item instanceof ToolMessage) {
                        ToolMessage toolMsg = (ToolMessage) item;
                        if (prePassedCallIds.contains(toolMsg.getId())) {
                            iterator.remove();
                        }
                    }
                }
            }

            if (true) {
                Iterator<HitlMessage> iterator = ret.getMessageList().iterator();
                while (iterator.hasNext()) {
                    HitlMessage next = iterator.next();
                    AiMessage item = next.toAiMessage();
                    if (item instanceof ToolMessage) {
                        ToolMessage toolMsg = (ToolMessage) item;
                        if (prePassedCallIds.contains(toolMsg.getId())) {
                            iterator.remove();
                        }
                    }
                }
            }

            // 按照 tool_calls 请求的顺序进行回填
            for (ToolCallRequest call : callList) {
                ToolMessage toolMsg = passedToolCallIdMap.get(call.getId());
                if (toolMsg != null) {
                    modelReq.getMessageList().add(toolMsg);
                    ret.getMessageList().add(HitlMessage.fromAiMessage(toolMsg));
                }
            }

        } else {
            // 不需要对齐调用顺序，直接添加就行
            for (Map.Entry<String, ToolMessage> entry : passedToolCallIdMap.entrySet()) {
                ToolMessage toolMsg = entry.getValue();
                if (!prePassedCallIds.contains(toolMsg.getId())) {
                    modelReq.getMessageList().add(toolMsg);
                    ret.getMessageList().add(HitlMessage.fromAiMessage(toolMsg));
                }
            }
        }

    }

    protected void recycleToolMessage(AiRequest modelReq, HitlAgentContext ctx) {
        // 处理上下文压缩
        // 回收较久之前的Tool消息内容，减少输入Token量，因为早起的工具调用结果，对接下来的推理影响已经不大了
        // 仅保留已被回收，提示如有需要，重新执行工具即可
        if (!ctx.isEnableRecycleToolMessage() && !ctx.isEnableRecycleToolArgument()) {
            return;
        }
        int toolCount = 0;

        int recycleToolMessageLastKeepCount = ctx.getRecycleToolMessageLastKeepCount() == null ? 20 : ctx.getRecycleToolMessageLastKeepCount();
        if (recycleToolMessageLastKeepCount <= 0) {
            recycleToolMessageLastKeepCount = 20;
        }
        int recycleToolMessageMinLength = ctx.getRecycleToolMessageMinLength() == null ? 512 : ctx.getRecycleToolMessageMinLength();
        if (recycleToolMessageMinLength <= 0) {
            recycleToolMessageMinLength = 512;
        }

        int recycleToolArgumentLastKeepCount = ctx.getRecycleToolArgumentLastKeepCount() == null ? 20 : ctx.getRecycleToolArgumentLastKeepCount();
        if (recycleToolArgumentLastKeepCount <= 0) {
            recycleToolArgumentLastKeepCount = 20;
        }
        int recycleToolArgumentMinLength = ctx.getRecycleToolArgumentMinLength() == null ? 512 : ctx.getRecycleToolArgumentMinLength();
        if (recycleToolArgumentMinLength <= 0) {
            recycleToolArgumentMinLength = 512;
        }

        int size = modelReq.getMessageList().size();

        for (int i = size - 1; i >= 0; i--) {
            AiMessage msg = modelReq.getMessageList().get(i);
            if (msg instanceof ToolMessage) {
                toolCount++;
            }

            if (ctx.isEnableRecycleToolMessage()) {
                if (toolCount > recycleToolMessageLastKeepCount) {
                    if (msg instanceof ToolMessage) {
                        ToolMessage toolMsg = (ToolMessage) msg;
                        String content = toolMsg.getText();
                        if (content.length() > recycleToolMessageMinLength) {
                            String rep = (String) RecycleTools.recycleArguments(content, recycleToolMessageMinLength, ctx.getRecycleMap());
                            toolMsg.setText(rep);
                            toolMsg.setRawMessage(null);
                            //String rep = "[recycled] tool result recycled; re-call if needed.";
                            //if(rep.length()<content.length()) {
                            //
                            //    toolMsg.setText(rep);
                            //}
                        }
                    }
                }
            }

            if (ctx.isEnableRecycleToolArgument()) {
                if (toolCount > recycleToolArgumentLastKeepCount) {
                    if (msg instanceof AssistantMessage) {
                        AssistantMessage assMsg = (AssistantMessage) msg;
                        List<ToolCallRequest> calls = assMsg.getToolCallRequestList();
                        if (calls != null && !calls.isEmpty()) {
                            for (ToolCallRequest func : calls) {
                                String arguments = func.getArguments();
                                if (arguments != null && arguments.length() > recycleToolArgumentMinLength) {
                                    try {
                                        Map<String, Object> argsMap = jsonSerializer.deserializeAsMap(arguments);
                                        RecycleTools.recycleArguments(argsMap, recycleToolArgumentMinLength, ctx.getRecycleMap());
                                        arguments = jsonSerializer.serialize(argsMap);
                                        func.setArguments(arguments);
                                    } catch (Exception e) {
                                        // log.warn("recycle tool call arguments error: " + e.getMessage(), e);
                                    }
                                }

                            }
                        }
                    }
                }
            }
        }

    }


}
