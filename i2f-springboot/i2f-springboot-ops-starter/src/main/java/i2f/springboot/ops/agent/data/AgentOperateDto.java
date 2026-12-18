package i2f.springboot.ops.agent.data;

import i2f.springboot.ops.openai.data.OpenAiOperateDto;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Agent 操作请求参数（继承 OpenAiOperateDto，保持前端协议字段一致）
 * <p>
 * 扩展字段：
 * <ul>
 *     <li>{@code sessionId}：前端会话标识，仅用于定位运行中的临时 ActiveRun（/interject、/cancel），
 *     服务端不跨请求保存会话状态</li>
 *     <li>{@code summaryNeedContinue}：总结轮后是否需要继续对话的前端标记，后端不依赖</li>
 *     <li>{@code autoApprovalToolTags}：前端配置的自动免审批工具标签集合</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc Agent 操作请求 DTO
 */
@Data
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class AgentOperateDto extends OpenAiOperateDto {

    /**
     * 前端会话标识（用于 /interject、/cancel 定位运行中的临时 ActiveRun）
     */
    protected String sessionId;

    /**
     * 总结轮后是否需要继续（仅透传，后端不依赖）
     */
    protected boolean summaryNeedContinue;

    /**
     * 自动免审批工具标签集合
     */
    protected List<String> autoApprovalToolTags;
}
