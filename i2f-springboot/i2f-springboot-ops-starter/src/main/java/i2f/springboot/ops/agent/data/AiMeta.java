package i2f.springboot.ops.agent.data;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Agent 模型访问元信息（baseUrl/apiKey）
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 模型访问元信息
 */
@Data
@NoArgsConstructor
public class AiMeta {
    protected String baseUrl;
    protected String apiKey;
}
