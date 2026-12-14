package i2f.ai.std.agent.hitl.test;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentResponse;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.HitlRequest;
import i2f.ai.std.agent.hitl.HitlStructureResult;
import i2f.ai.std.agent.hitl.tool.impl.FullAccessHitlToolCallApprovalStrategy;

/**
 * 非交互式冒烟验证入口（基于 TestAgent 的模型/工具装配）
 * <p>
 * 用法：
 * <ul>
 *     <li>java -jar i2f-tools-hitl-test.jar chat：基础多轮对话 + 自动工具调用（DatetimeTools）</li>
 *     <li>java -jar i2f-tools-hitl-test.jar structure：结构化输出（DateVo）</li>
 * </ul>
 * 依赖环境变量：DASHSCOPE_OPENAI_URL、DASHSCOPE_API_KEY
 */
public class HitlSmokeTest {

    public static void main(String[] args) {
        String mode = (args != null && args.length > 0) ? args[0] : "chat";
        HitlTestLog.init(mode);
        try {
            TestAgent bean = new TestAgent();
            bean.createAgent();
            HitlAgent agent = bean.agent;

            if ("structure".equals(mode)) {
                runStructure(agent);
            } else {
                runChat(agent);
            }
        } finally {
            HitlTestLog.finish();
        }
        System.exit(0);
    }

    protected static HitlAgentResponse newSession(HitlAgent agent, String systemPrompt, HitlAgentContext ctx) {
        HitlAgentResponse resp = agent.createSession(new HitlRequest().system(systemPrompt), ctx);
        resp.onEvent(event -> HitlTestLog.event(event));
        return resp;
    }

    protected static void resolveApprovalAll(HitlAgent agent, HitlAgentResponse resp) {
        int guard = 0;
        while (HitlAgentResponse.RunStatus.approval.equals(resp.getRunStatus()) && guard++ < 5) {
            System.out.println("resolveApproval: approve all, round=" + guard);
            agent.resolveApproval(resp, null);
        }
    }

    protected static void runChat(HitlAgent agent) {
        HitlAgentContext ctx = new HitlAgentContext();
        HitlAgentResponse resp = newSession(agent, "你是一个简洁的助手，回答尽量简短。", ctx);

        agent.append(resp, new HitlRequest().user("现在几点了？请调用工具获取当前时间，然后用一句话告诉我。"));
        resolveApprovalAll(agent, resp);
        printResult(agent, resp, "turn-1");

        if (HitlAgentResponse.RunStatus.finish.equals(resp.getRunStatus())) {
            agent.append(resp, new HitlRequest().user("回复：收到"));
            resolveApprovalAll(agent, resp);
            printResult(agent, resp, "turn-2");
        }
    }

    protected static void runStructure(HitlAgent agent) {
        HitlAgentContext ctx = new HitlAgentContext();
        ctx.setEnableStructureResult(true);
        ctx.setStructureResultType(DateVo.class);
        ctx.setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy());

        HitlAgentResponse resp = newSession(agent, "你是一个简洁的助手。", ctx);
        agent.append(resp, new HitlRequest().user("现在几点了？"));
        resolveApprovalAll(agent, resp);

        System.out.println("========== structure result ==========");
        System.out.println("runStatus=" + resp.getRunStatus());
        HitlStructureResult obj = resp.structureResult();
        System.out.println(agent.getJsonSerializer().serialize(obj));
    }

    protected static void printResult(HitlAgent agent, HitlAgentResponse resp, String tag) {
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
