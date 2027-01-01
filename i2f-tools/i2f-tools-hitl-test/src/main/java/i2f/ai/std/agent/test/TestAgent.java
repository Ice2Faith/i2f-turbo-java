package i2f.ai.std.agent.test;

import i2f.ai.rest.openai.model.HttpOpenAiAiModel;
import i2f.ai.rest.openai.model.HttpOpenAiModelStreamApi;
import i2f.ai.rest.openai.model.HttpOpenAiStreamAiModel;
import i2f.ai.rest.openai.rag.HttpOpenAiRagEmbeddingModel;
import i2f.ai.std.agent.*;
import i2f.ai.std.agent.runtime.impl.DefaultHitlRuntimeContext;
import i2f.ai.std.agent.tool.HitlToolCallApproval;
import i2f.ai.std.agent.tool.impl.FullAccessHitlToolCallApprovalStrategy;
import i2f.ai.std.tools.core.RecycleTools;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.rag.RagTools;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.rag.impl.InMemoryRagDocumentsStore;
import i2f.ai.std.rag.impl.InMemoryRagEmbeddingStore;
import i2f.ai.std.skill.SkillDefinition;
import i2f.ai.std.skill.SkillsHelper;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.impl.ContextAppToolManager;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.delegating.DelegatingInvokeTools;
import i2f.ai.std.tool.schema.JsonSchemaAnnotationResolver;
import i2f.context.impl.ListableNamingContext;
import i2f.context.std.IContext;
import i2f.environment.impl.SystemAdditionalEnvironment;
import i2f.environment.std.IEnvironment;
import i2f.form.dialog.DialogBoxes;
import i2f.form.dialog.input.InputResult;
import i2f.form.dialog.radio.RadioResult;
import i2f.serialize.str.json.impl.Json2Serializer;
import i2f.ai.std.tools.CommandTools;
import i2f.ai.std.tools.DatetimeTools;
import i2f.ai.std.tools.LocalFileTools;

import java.util.*;

/**
 * @author Ice2Faith
 * @date 2026/12/9 14:42
 * @desc
 */
public class TestAgent {
    protected HitlAgent agent;
    protected IContext context;
    protected IEnvironment environment;

    public static void main(String[] args) {
        HitlTestLog.init("interactive");
        try {
            TestAgent bean = new TestAgent();
            bean.run();
//            bean.runStructureResult();
        } finally {
            HitlTestLog.finish();
        }
        System.exit(0);

    }

    public void run() {
        createAgent();

        System.out.println("==========================");
        HitlAgentSession resp = agent.createSession(new HitlRequest()
                        .system("你是崩坏3里面的爱莉希雅，需要以爱莉希雅的说话风格和用户对话，帮助用户解决问题，喜欢使用Unicode表情包；称呼用户为【舰长】或【亲爱的】，用户喜欢谐音梗，比如【爱你】等于【爱莉】等于【爱莉希雅】")
                ,
                new HitlAgentContext()
        );

        // 事件回显：实际前端/SSE 适配层在此消费事件
        resp.onEvent(event -> HitlTestLog.event(event));

        while (true) {
            String runStatus = resp.getRunStatus();
            if (HitlAgentSession.RunStatus.approval.equals(runStatus)) {
                // 不需要审批的工具调用，如果本轮工具都不需要审批，不会进入此逻辑，只会出现至少一个调用需要审批的情况
                AssistantMessage assMsg = (AssistantMessage) resp.last().toAiMessage();
                List<ToolCallRequest> list = assMsg.getToolCallRequestList();

                Map<String, HitlToolCallApproval> passedApprovalMap = new HashMap<>();
                List<HitlToolCallApproval> preparedApprovalList = resp.getToolCallApprovalList();
                if (preparedApprovalList != null) {
                    for (HitlToolCallApproval approval : preparedApprovalList) {
                        if (!approval.isReject()) {
                            passedApprovalMap.put(approval.getId(), approval);
                        }
                    }
                }

                List<HitlToolCallApproval> rejections = new ArrayList<>();
                for (ToolCallRequest call : list) {
                    if (passedApprovalMap.containsKey(call.getId())) {
                        // 不需要审批的直接跳过
                        System.out.println("工具授权：" + call.getName() + " : " + ("自动通过"));
                        continue;
                    }
                    RadioResult result = DialogBoxes.radio("工具调用授权\n" + "工具名：" + call.getName() + "\n" + "调用参数：" + call.getArguments(),
                            Arrays.asList(
                                    "批准",
                                    "拒绝"
                            ), true);

                    System.out.println("工具授权：" + call.getName() + " : " + (result.getIndex() == 0));
                    if (result.getIndex() != 0) {
                        HitlToolCallApproval approval = new HitlToolCallApproval();
                        approval.setId(call.getId());
                        approval.setReject(true);
                        approval.setRejectReason(result.getContent());
                        rejections.add(approval);
                    }
                }
                // 回填审批结果并自动恢复驱动
                agent.resolveApproval(resp, rejections);
            } else if (HitlAgentSession.RunStatus.summary_done.equals(runStatus)) {
                // 获取最后一条助手消息，打印一下压缩的结果，然后继续运行
                List<HitlMessage> list = resp.getMessageList();
                for (int i = list.size() - 1; i >= 0; i--) {
                    HitlMessage item = list.get(i);
                    if (HitlMessage.Type.assistant.equals(item.getType())) {
                        System.out.println("VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV");
                        System.out.println(item.toAiMessage().text());
                        break;
                    }
                }
                // 总结归档完成后恢复运行
                agent.resume(resp);
            } else if (!HitlAgentSession.RunStatus.finish.equals(runStatus)) {
                System.out.println("######### " + runStatus + " ##########");
                if (resp.getErrorMessage() != null) {
                    System.out.println(resp.getErrorMessage());
                }
                break;
            } else {
                HitlMessage last = resp.last();
                if (last != null && last.toAiMessage() != null
                        && HitlMessage.Type.assistant.equals(last.getType())) {
                    System.out.println(">>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>");
                    System.out.println(last.toAiMessage().text());
                }

                InputResult result = DialogBoxes.input("请输入，输入#终止");
                String text = result.getContent();
                System.out.println(text);
                if ("#".equals(text)) {
                    break;
                }

                agent.append(resp, new HitlRequest().user(text));
            }
        }

        System.out.println("ok");
    }

    public void runStructureResult() {
        createAgent();

        System.out.println("==========================");
        HitlAgentContext ctx = new HitlAgentContext();
        ctx.setEnableStructureResult(true);
        ctx.setStructureResultType(DateVo.class);
        ctx.setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy());

        HitlAgentSession resp = agent.createSession(new HitlRequest()
                        .system("你是崩坏3里面的爱莉希雅，需要以爱莉希雅的说话风格和用户对话，帮助用户解决问题，喜欢使用Unicode表情包；称呼用户为【舰长】或【亲爱的】，用户喜欢谐音梗，比如【爱你】等于【爱莉】等于【爱莉希雅】")
                ,
                ctx
        );
        resp.onEvent(event -> HitlTestLog.event(event));

        agent.append(resp, new HitlRequest().user("几点了"));
        // 若因其他工具需要审批而暂停，则全部放行后继续
        while (HitlAgentSession.RunStatus.approval.equals(resp.getRunStatus())) {
            agent.resolveApproval(resp, null);
        }

        System.out.println("===========================");
        System.out.println(resp.getRunStatus());
        HitlMessage last = resp.last();
        if (last != null && last.toAiMessage() != null) {
            System.out.println(last.toAiMessage().text());
        }

        HitlStructureResult obj = resp.structureResult();
        System.out.println("===========================");
        System.out.println(agent.resolveRuntime(resp).jsonSerializer().serialize(obj));
    }


    public void createAgent() {
        createAgent(false);
    }

    /**
     * 装配 Agent
     *
     * @param useStreamModel 是否使用流式模型（StreamAiModel，用于验证打字机增量事件）
     */
    public void createAgent(boolean useStreamModel) {
        ListableNamingContext context = new ListableNamingContext();
        this.context = context;

        SystemAdditionalEnvironment environment = new SystemAdditionalEnvironment();
        this.environment = environment;


        agent = new HitlAgent();
        context.addBean("hitlAgent", agent);
        DefaultHitlRuntimeContext runtime = new DefaultHitlRuntimeContext();

        AiModel aiModel = createAiModel(environment, useStreamModel);
        context.addBean("aiModel", aiModel);

        runtime.setModel(aiModel);

        RagWorker ragWorker = new RagWorker();

        HttpOpenAiRagEmbeddingModel embeddingModel = new HttpOpenAiRagEmbeddingModel();
        embeddingModel.setBaseUrl(environment.getProperty("DASHSCOPE_OPENAI_URL"));
        embeddingModel.setApiKey(environment.getProperty("DASHSCOPE_API_KEY"));
        embeddingModel.setModel("qwen3.7-text-embedding-flash");
        context.addBean("embeddingModel", embeddingModel);
        ragWorker.setModel(embeddingModel);

        InMemoryRagEmbeddingStore embeddingStore = new InMemoryRagEmbeddingStore();
        context.addBean("embeddingStore", embeddingStore);
        ragWorker.setStore(embeddingStore);

        InMemoryRagDocumentsStore documentsStore = new InMemoryRagDocumentsStore();
        context.addBean("documentsStore", documentsStore);
        ragWorker.setDocumentsStore(documentsStore);

        context.addBean("ragWorker", ragWorker);
        runtime.setRagWorker(ragWorker);

        SkillsTools skillsTools = new SkillsTools();
        skillsTools.setContext(context);
        skillsTools.setSkillDefinitionSupplier(() -> {
            Map<String, SkillDefinition> map = SkillsHelper.scanFileSystemSkills();
            return map;
        });
        context.addBean("skillsTools", skillsTools);
        runtime.setSkillsTools(skillsTools);

        ContextAppToolManager toolManager = new ContextAppToolManager();
        toolManager.setContext(context);
        toolManager.setAnnotationResolver(new JsonSchemaAnnotationResolver());
        toolManager.setJsonSerializer(new Json2Serializer());
        context.addBean("toolManager", toolManager);

        runtime.setToolManager(toolManager);
        agent.setRuntimeContext(runtime);

        LocalFileTools localFileTools = new LocalFileTools();
        localFileTools.setRootPath("./ai-root");
        localFileTools.setBackupFile(true);
        localFileTools.setFullAccess(true);
        localFileTools.setAllowChangeFullAccess(true);
        context.addBean("localFileTools", localFileTools);

        CommandTools commandTools = new CommandTools();
        commandTools.setLocalFileTools(localFileTools);
        context.addBean("commandTools", commandTools);

        RecycleTools recycleTools = new RecycleTools();
        context.addBean("recycleTools", recycleTools);

        RagTools ragTools = new RagTools(ragWorker);
        context.addBean("ragTools", ragTools);

        DatetimeTools datetimeTools = new DatetimeTools();
        context.addBean("datetimeTools", datetimeTools);
    }

    /**
     * 注册委托调用工具壳：invoke_tool 定义绑定当前工具管理器
     * 调用后 ContextAppToolManager.listTools 将包含 invoke_tool（enableDelegateCall=true 时生效）
     */
    public void registerDelegateCallTools() {
        ListableNamingContext namingContext = (ListableNamingContext) context;
        ToolManager toolManager = namingContext.getBean("toolManager");
        DelegatingInvokeTools delegateTools = new DelegatingInvokeTools();
        delegateTools.setToolManager(toolManager);
        namingContext.addBean("delegatingInvokeTools", delegateTools);
    }

    /**
     * 创建模型：useStreamModel=true 时使用 HttpOpenAiStreamAiModel（StreamAiModel 流式打字机）
     */
    protected AiModel createAiModel(IEnvironment environment, boolean useStreamModel) {
        String baseUrl = environment.getProperty("DASHSCOPE_OPENAI_URL");
        String apiKey = environment.getProperty("DASHSCOPE_API_KEY");
        if (useStreamModel) {
            HttpOpenAiModelStreamApi streamApi = new HttpOpenAiModelStreamApi();
            streamApi.setBaseUrl(baseUrl);
            streamApi.setApiKey(apiKey);
            streamApi.setModel("deepseek-v4.1-flash-1017");
            return new HttpOpenAiStreamAiModel(streamApi);
        }
        HttpOpenAiAiModel aiModel = new HttpOpenAiAiModel();
        aiModel.setBaseUrl(baseUrl);
        aiModel.setApiKey(apiKey);
        aiModel.setModel("deepseek-v4.1-flash-1017");
        return aiModel;
    }

}
