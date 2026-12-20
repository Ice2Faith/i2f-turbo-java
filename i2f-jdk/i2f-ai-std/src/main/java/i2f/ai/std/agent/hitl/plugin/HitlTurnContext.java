package i2f.ai.std.agent.hitl.plugin;

import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext;
import i2f.ai.std.model.AiRequest;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 每轮推理上下文（所有插件回调的参数载体，不进入 Session 快照）
 * <p>
 * 每轮推理创建一次，承载会话、控制面、运行期上下文、本轮模型请求、推理序号与本轮临时扩展数据。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 每轮推理插件上下文
 */
@Data
@NoArgsConstructor
public class HitlTurnContext {
    /**
     * 当前会话数据面
     */
    protected HitlAgentSession session;
    /**
     * 控制面配置
     */
    protected HitlAgentContext agentContext;
    /**
     * 本轮生效的运行期依赖上下文
     */
    protected HitlRuntimeContext runtime;
    /**
     * 本轮模型请求
     */
    protected AiRequest modelReq;
    /**
     * 本轮推理序号（对应 currentInferCount）
     */
    protected int turnIndex;
    /**
     * 本轮临时扩展数据（不持久化）
     */
    protected Map<String, Object> extensions = new LinkedHashMap<>();
    /**
     * 本轮生效的不可变插件管线快照
     */
    protected HitlPipeline pipeline;

    /**
     * 获取本轮临时扩展数据（懒初始化）
     */
    public Map<String, Object> extensions() {
        if (extensions == null) {
            extensions = new LinkedHashMap<>();
        }
        return extensions;
    }

    /**
     * 写入本轮临时扩展数据
     */
    public HitlTurnContext extension(String key, Object value) {
        extensions().put(key, value);
        return this;
    }

    /**
     * 获取本轮临时扩展数据
     */
    public Object getExtension(String key) {
        Map<String, Object> map = this.extensions;
        return map == null ? null : map.get(key);
    }
}
