package i2f.springboot.ops.agent.data;

import i2f.springboot.ops.openai.data.OpenAiOperateDto;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Agent 操作请求参数（继承旧 OpenAiOperateDto，保持旧前端协议字段完全兼容）
 * <p>
 * 扩展字段仅用于新协议：
 * <ul>
 *     <li>{@code sessionId}：前端会话标识，仅用于定位运行中的临时 ActiveRun（/interject、/cancel），
 *     服务端不跨请求保存会话状态</li>
 *     <li>{@code summaryNeedContinue}：总结轮后是否需要继续对话的兼容标记，后端不依赖</li>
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
     * 总结轮后是否需要继续（仅兼容透传，后端不依赖）
     */
    protected boolean summaryNeedContinue;

    /**
     * 自动免审批工具标签集合
     */
    protected List<String> autoApprovalToolTags;
}
