package i2f.springboot.ops.ai.data;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/19 17:05
 * @desc
 */
@Data
@NoArgsConstructor
public abstract class BaseAiOperateDto {
    /**
     * 模型访问元信息（baseUrl / apiKey）
     */
    protected AiMeta meta;

    /**
     * 是否全量放行工具调用审批
     */
    protected boolean enableFullAccess = false;

    /**
     * Truth 关键事实内容
     */
    protected String truthContent;

    public abstract String extractModel();
}
