package i2f.ai.std.agent.hitl.test.gui;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.test.TestAgent;

/**
 * GUI 验证工程使用的 HitlAgent 装配工厂
 * <p>
 * 复用 {@link TestAgent#createAgent()} 的模型/工具/RAG/技能装配，避免在 GUI 中重复维护一套配置。
 *
 * @author Ice2Faith
 * @date 2026/12/15
 * @desc HitlAgent GUI 装配工厂
 */
public class GuiHitlAgentFactory {

    private GuiHitlAgentFactory() {
    }

    /**
     * 创建一个已完成装配的 HitlAgent（等价于 TestAgent 的装配结果）
     *
     * @return HitlAgent 实例
     */
    public static HitlAgent createAgent() {
        AccessibleTestAgent holder = new AccessibleTestAgent();
        holder.createAgent();
        return holder.getAgentInstance();
    }

    /**
     * 通过子类暴露 TestAgent 的 protected agent 字段（GUI 位于不同子包）
     */
    protected static class AccessibleTestAgent extends TestAgent {
        public HitlAgent getAgentInstance() {
            return this.agent;
        }
    }
}
