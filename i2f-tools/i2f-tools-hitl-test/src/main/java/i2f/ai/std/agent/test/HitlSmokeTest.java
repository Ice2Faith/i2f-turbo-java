package i2f.ai.std.agent.test;

import i2f.ai.std.agent.HitlAgent;
import i2f.ai.std.agent.HitlAgentContext;
import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.agent.HitlMessage;
import i2f.ai.std.agent.HitlRequest;
import i2f.ai.std.agent.HitlStructureResult;
import i2f.ai.std.agent.event.HitlAgentEventType;
import i2f.ai.std.agent.internal.HitlDelegateCallSupport;
import i2f.ai.std.agent.store.DefaultHitlAgentSessionStore;
import i2f.ai.std.agent.test.gui.HitlGuiApp;
import i2f.ai.std.agent.tool.impl.FullAccessHitlToolCallApprovalStrategy;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 非交互式冒烟验证入口（基于 TestAgent 的模型/工具装配）
 * <p>
 * 用法：
 * <ul>
 *     <li>java -jar i2f-tools-hitl-test.jar chat：基础多轮对话 + 自动工具调用（DatetimeTools）</li>
 *     <li>java -jar i2f-tools-hitl-test.jar structure：结构化输出（DateVo）</li>
 *     <li>java -jar i2f-tools-hitl-test.jar persist：固定 sessionId 的结构化完成后序列化/加载回归</li>
 *     <li>java -jar i2f-tools-hitl-test.jar stream：流式模型（StreamAiModel）打字机增量事件分步输出（think / content 分割行）</li>
 *     <li>java -jar i2f-tools-hitl-test.jar delegate：委托调用冒烟（enableDelegateCall=true + invoke_tool，封包/解包绝对透明验证）</li>
 *     <li>java -jar i2f-tools-hitl-test.jar gui：启动 Swing GUI 验证台</li>
 * </ul>
 * 依赖环境变量：DASHSCOPE_OPENAI_URL、DASHSCOPE_API_KEY
 */
public class HitlSmokeTest {

    /**
     * 固定会话标识：用于持久化回归时验证同一 sessionId 的序列化/加载
     */
    protected static final String FIXED_SESSION_ID = "fixed-session-structure-001";

    public static void main(String[] args) {
        String mode = (args != null && args.length > 0) ? args[0] : "chat";
        if ("gui".equals(mode)) {
            // GUI 模式由 HitlGuiApp 自行初始化日志并保持窗口事件循环
            HitlGuiApp.main(args);
            return;
        }
        HitlTestLog.init(mode);
        try {
            TestAgent bean = new TestAgent();
            bean.createAgent("stream".equals(mode));
            HitlAgent agent = bean.agent;

            if ("structure".equals(mode)) {
                runStructure(agent);
            } else if ("persist".equals(mode)) {
                runPersist(agent);
            } else if ("stream".equals(mode)) {
                runStream(agent);
            } else if ("delegate".equals(mode)) {
                bean.registerDelegateCallTools();
                runDelegateCall(agent);
            } else {
                runChat(agent);
            }
        } finally {
            HitlTestLog.finish();
        }
        System.exit(0);
    }

    protected static HitlAgentSession newSession(HitlAgent agent, String systemPrompt, HitlAgentContext ctx) {
        HitlAgentSession resp = agent.createSession(new HitlRequest().system(systemPrompt), ctx);
        resp.onEvent(event -> HitlTestLog.event(event));
        return resp;
    }

    protected static void resolveApprovalAll(HitlAgent agent, HitlAgentSession resp) {
        int guard = 0;
        while (HitlAgentSession.RunStatus.approval.equals(resp.getRunStatus()) && guard++ < 5) {
            System.out.println("resolveApproval: approve all, round=" + guard);
            agent.resolveApproval(resp, null);
        }
    }

    protected static void runChat(HitlAgent agent) {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentSession resp = newSession(agent, "你是一个简洁的助手，回答尽量简短。", ctx);

        agent.append(resp, new HitlRequest().user("现在几点了？请调用工具获取当前时间，然后用一句话告诉我。"));
        resolveApprovalAll(agent, resp);
        printResult(agent, resp, "turn-1");

        if (HitlAgentSession.RunStatus.finish.equals(resp.getRunStatus())) {
            agent.append(resp, new HitlRequest().user("回复：收到"));
            resolveApprovalAll(agent, resp);
            printResult(agent, resp, "turn-2");
        }
    }

    /**
     * 流式打字机冒烟：模型使用 StreamAiModel，基于 echo_assistant_delta 增量事件
     * 按 step/currStep（start → think → content）输出步骤分割行，便于区分思考内容与正文内容
     */
    protected static void runStream(HitlAgent agent) {
        HitlAgentContext ctx = new HitlAgentContext();
        // 关闭工具/技能/RAG/历史压缩，聚焦模型流式增量分步输出
        ctx.setEnableTools(false);
        ctx.setEnableSkills(false);
        ctx.setEnableRags(false);
        ctx.setEnableLruTools(false);
        ctx.setEnableLruToolRecommend(false);
        ctx.setEnableSkillRecommend(false);
        ctx.setEnableTruncateHistory(false);
        ctx.setEnableSummaryHistory(false);
        ctx.setEnableRecycleToolMessage(false);
        ctx.setEnableRecycleToolArgument(false);

        HitlAgentSession resp = agent.createSession(
                new HitlRequest().system("你是一个简洁的助手，回答尽量简短。"), ctx);
        StreamStepPrinter printer = new StreamStepPrinter();
        resp.onEvent(event -> {
            if (HitlAgentEventType.ECHO_ASSISTANT_DELTA.equals(event.getType())) {
                printer.accept(event);
                return;
            }
            // 非增量事件前先结束当前打字机行，避免日志粘连
            printer.finishLine();
            HitlTestLog.event(event);
        });

        agent.append(resp, new HitlRequest().user("请先认真思考，再用一两句话回答：为什么天空是蓝色的？"));
        resolveApprovalAll(agent, resp);
        printer.finishLine();

        System.out.println("========== stream result ==========");
        System.out.println("runStatus=" + resp.getRunStatus());
        System.out.println("deltaCount=" + printer.getDeltaCount());
        System.out.println("stepHistory=" + printer.getStepHistory());
        requireTrue(HitlAgentSession.RunStatus.finish.equals(resp.getRunStatus()),
                "stream runStatus not finish: " + resp.getRunStatus());
        requireTrue(printer.getDeltaCount() > 0, "no echo_assistant_delta event received");
        requireTrue(printer.getStepHistory().contains(StreamStepPrinter.STEP_CONTENT),
                "content step not observed: " + printer.getStepHistory());
        HitlMessage last = resp.last();
        requireTrue(last != null && last.toAiMessage() != null, "stream last message is null");
        String assistantText = last.toAiMessage().text();
        requireTrue(assistantText != null && assistantText.equals(printer.getText()),
                "assistant text mismatch delta accumulation: assistant=" + assistantText
                        + ", delta=" + printer.getText());
        System.out.println("assistant=" + assistantText);
        System.out.println("messageCount=" + resp.getMessageList().size());
    }

    /**
     * 委托调用冒烟：enableDelegateCall=true 且注册 invoke_tool，
     * 真实模型通过 invoke_tool 间接调用工具，验证封包/解包绝对透明（事件与历史均为真实工具名）
     */
    protected static void runDelegateCall(HitlAgent agent) {
        HitlAgentContext ctx = new HitlAgentContext();
        ctx.setEnableDelegateCall(true);
        ctx.setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy());

        HitlAgentSession resp = newSession(agent, "你是一个简洁的助手，回答尽量简短。", ctx);
        // 记录工具调用事件，验证解包后为真实工具名（invoke_tool 不泄漏）
        List<String> requestToolNames = new ArrayList<>();
        resp.onEvent(event -> {
            if (HitlAgentEventType.REQUEST_TOOL.equals(event.getType()) && event.getData() instanceof ToolCallRequest) {
                requestToolNames.add(((ToolCallRequest) event.getData()).getName());
            }
        });

        agent.append(resp, new HitlRequest().user("现在几点了？请调用 get_current_datetime 工具获取当前时间，然后用一句话告诉我。"));
        resolveApprovalAll(agent, resp);
        printResult(agent, resp, "delegate");

        requireTrue(HitlAgentSession.RunStatus.finish.equals(resp.getRunStatus()),
                "delegate runStatus not finish: " + resp.getRunStatus());
        requireTrue(!requestToolNames.isEmpty(), "no request tool event observed");
        requireTrue(!requestToolNames.contains(HitlDelegateCallSupport.INVOKE_TOOL),
                "invoke_tool leaked into request tool events: " + requestToolNames);
        // 历史消息不残留 invoke_tool 调用
        for (HitlMessage item : resp.getMessageList()) {
            AiMessage ai = item == null ? null : item.toAiMessage();
            if (ai instanceof AssistantMessage) {
                List<ToolCallRequest> calls = ((AssistantMessage) ai).getToolCallRequestList();
                if (calls != null) {
                    for (ToolCallRequest call : calls) {
                        requireTrue(!HitlDelegateCallSupport.INVOKE_TOOL.equals(call.getName()),
                                "invoke_tool leaked into history assistant calls");
                    }
                }
            }
        }
        System.out.println("requestToolNames=" + requestToolNames);
        System.out.println("delegate regression PASS");
    }

    protected static void runStructure(HitlAgent agent) {
        HitlAgentContext ctx = new HitlAgentContext();
        ctx.setEnableStructureResult(true);
        ctx.setStructureResultType(DateVo.class);
        ctx.setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy());

        HitlAgentSession resp = newSession(agent, "你是一个简洁的助手。", ctx);
        agent.append(resp, new HitlRequest().user("现在几点了？"));
        resolveApprovalAll(agent, resp);

        System.out.println("========== structure result ==========");
        System.out.println("runStatus=" + resp.getRunStatus());
        HitlStructureResult obj = resp.structureResult();
        System.out.println(agent.resolveRuntime(resp).jsonSerializer().serialize(obj));
    }

    /**
     * 固定 sessionId 的序列化/加载回归：
     * 结构化输出完成后写入默认存储，再按同一 sessionId 加载，校验关键状态等价，并继续驱动一轮后再次保存/加载
     */
    protected static void runPersist(HitlAgent agent) {
        HitlAgentContext ctx = new HitlAgentContext();
        ctx.setEnableStructureResult(true);
        ctx.setStructureResultType(DateVo.class);
        ctx.setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy());

        HitlAgentSession resp = newSession(agent, "你是一个简洁的助手。", ctx);
        // 固定会话标识，便于重复执行时验证同一路径的覆盖保存与加载
        resp.setSessionId(FIXED_SESSION_ID);
        System.out.println("fixedSessionId=" + resp.getSessionId());

        agent.append(resp, new HitlRequest().user("现在几点了？"));
        resolveApprovalAll(agent, resp);

        System.out.println("========== original structure result ==========");
        System.out.println("runStatus=" + resp.getRunStatus());
        HitlStructureResult originResult = resp.structureResult();
        requireTrue(originResult != null, "original structureResult is null, runStatus=" + resp.getRunStatus());
        String originResultJson = agent.resolveRuntime(resp).jsonSerializer().serialize(originResult);
        System.out.println("structureResult=" + originResultJson);

        DefaultHitlAgentSessionStore store = new DefaultHitlAgentSessionStore();
        store.store(resp);
        File dataFile = store.resolveSessionFile(FIXED_SESSION_ID);
        System.out.println("persistFile=" + dataFile.getAbsolutePath());
        requireTrue(dataFile.isFile(), "session data file not exists: " + dataFile.getAbsolutePath());

        HitlAgentSession loaded = store.load(FIXED_SESSION_ID);
        requireTrue(loaded != null, "loaded session is null");
        requireTrue(FIXED_SESSION_ID.equals(loaded.getSessionId()),
                "sessionId mismatch: " + loaded.getSessionId());
        requireTrue(resp.getRunStatus().equals(loaded.getRunStatus()),
                "runStatus mismatch: " + loaded.getRunStatus());
        requireTrue(resp.getMessageList().size() == loaded.getMessageList().size(),
                "messageList size mismatch: origin=" + resp.getMessageList().size()
                        + ", loaded=" + loaded.getMessageList().size());
        requireTrue(resp.historyMessages().size() == loaded.historyMessages().size(),
                "historyList size mismatch: origin=" + resp.historyMessages().size()
                        + ", loaded=" + loaded.historyMessages().size());
        requireTrue(loaded.structureResult() != null, "loaded structureResult is null");
        String loadedResultJson = agent.resolveRuntime(loaded).jsonSerializer().serialize(loaded.structureResult());
        requireTrue(originResultJson.equals(loadedResultJson),
                "structureResult mismatch: origin=" + originResultJson + ", loaded=" + loadedResultJson);
        HitlMessage originLast = resp.last();
        HitlMessage loadedLast = loaded.last();
        requireTrue(loadedLast != null && loadedLast.toAiMessage() != null
                        && originLast != null && originLast.toAiMessage() != null
                        && originLast.toAiMessage().text().equals(loadedLast.toAiMessage().text()),
                "last message mismatch");
        requireTrue(loaded.getContext() != null, "loaded context is null");
        requireTrue(loaded.getContext().isEnableStructureResult(), "loaded context enableStructureResult lost");

        System.out.println("========== loaded session ==========");
        System.out.println("sessionId=" + loaded.getSessionId());
        System.out.println("runStatus=" + loaded.getRunStatus());
        System.out.println("messageCount=" + loaded.getMessageList().size()
                + ", historyCount=" + loaded.historyMessages().size());
        System.out.println("structureResult=" + loadedResultJson);

        // 恢复后的会话继续驱动：接口类型字段无法由 JSON 还原，由使用方重新注入策略
        loaded.onEvent(event -> HitlTestLog.event(event));
        loaded.getContext().setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy());
        int beforeCount = loaded.getMessageList().size();
        agent.append(loaded, new HitlRequest().user("回复：收到"));
        resolveApprovalAll(agent, loaded);
        printResult(agent, loaded, "loaded-continue");
        requireTrue(HitlAgentSession.RunStatus.finish.equals(loaded.getRunStatus()),
                "continue runStatus not finish: " + loaded.getRunStatus());
        requireTrue(loaded.getMessageList().size() > beforeCount,
                "loaded session append not written into messageList");

        store.store(loaded);
        HitlAgentSession reloaded = store.load(FIXED_SESSION_ID);
        requireTrue(reloaded != null && FIXED_SESSION_ID.equals(reloaded.getSessionId()),
                "reloaded session invalid");
        requireTrue(reloaded.getMessageList().size() == loaded.getMessageList().size(),
                "reloaded messageList size mismatch: loaded=" + loaded.getMessageList().size()
                        + ", reloaded=" + reloaded.getMessageList().size());
        System.out.println("persist regression PASS");
    }

    protected static void requireTrue(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException("ASSERT FAILED: " + message);
        }
    }

    protected static void printResult(HitlAgent agent, HitlAgentSession resp, String tag) {
        System.out.println("========== " + tag + " ==========");
        System.out.println("runStatus=" + resp.getRunStatus());
        if (resp.getErrorMessage() != null) {
            System.out.println("errorMessage=" + resp.getErrorMessage());
        }
        HitlMessage last = resp.last();
        if (last != null && last.toAiMessage() != null) {
            System.out.println("lastType=" + last.getType());
            System.out.println("assistant=" + last.toAiMessage().text());
        }
        System.out.println("messageCount=" + resp.getMessageList().size());
    }
}
