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
    /**
     * 模型服务地址
     */
    protected String baseUrl;
    /**
     * 模型服务访问密钥
     */
    protected String apiKey;
}
