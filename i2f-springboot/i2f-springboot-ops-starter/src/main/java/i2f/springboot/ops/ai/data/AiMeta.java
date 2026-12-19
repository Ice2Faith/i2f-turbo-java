package i2f.springboot.ops.ai.data;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/4/30 20:28
 * @desc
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
