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
    protected String id;
    protected String name;
    protected boolean reject;
    protected String rejectReason;
}
