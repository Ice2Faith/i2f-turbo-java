package i2f.ai.std.agent.hitl.tool;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * HitlAgent 工具调用审批项
 * <p>
 * 对应一次工具调用的审批结论：{@code id} 为工具调用标识，
 * {@code reject=true} 表示拒绝执行并回填拒绝占位文本，{@code rejectReason} 为拒绝原因。
 *
 * @author Ice2Faith
 * @date 2026/12/7 11:01
 * @desc 工具调用审批项
 */
@Data
@NoArgsConstructor
public class HitlToolCallApproval implements BaseMutator<HitlToolCallApproval> {
    /**
     * 工具调用标识（对应 ToolCallRequest.id）
     */
    protected String id;
    /**
     * 是否拒绝执行
     */
    protected boolean reject;
    /**
     * 拒绝原因（reject=true 时可提供）
     */
    protected String rejectReason;
}
