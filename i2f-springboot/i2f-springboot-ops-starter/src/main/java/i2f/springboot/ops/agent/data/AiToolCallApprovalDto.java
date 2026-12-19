package i2f.springboot.ops.agent.data;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Agent 工具调用审批项（基座消息语义）
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 工具调用审批项
 */
@Data
@NoArgsConstructor
public class AiToolCallApprovalDto {
    /**
     * 工具调用标识（对应 ToolCallRequest.id）
     */
    protected String id;
    /**
     * 工具名称
     */
    protected String name;
    /**
     * 是否拒绝本次调用
     */
    protected boolean reject;
    /**
     * 拒绝原因
     */
    protected String rejectReason;
}
