package i2f.ai.std.agent.hitl.tool;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * HitlAgent 工具预执行结果
 * <p>
 * 外部提前执行工具后写入会话的 {@code toolPreCalledResultList}，
 * 驱动执行到同 {@code id} 的工具调用时直接采用该结果内容，不会真正调用工具。
 *
 * @author Ice2Faith
 * @date 2026/12/7 11:08
 * @desc 外部预执行工具结果
 */
@Data
@NoArgsConstructor
public class HitlToolPreCalledResult implements BaseMutator<HitlToolPreCalledResult> {
    /**
     * 工具调用标识（对应 ToolCallRequest.id）
     */
    protected String id;
    /**
     * 预执行结果内容（直接作为工具结果回填）
     */
    protected String content;
}
