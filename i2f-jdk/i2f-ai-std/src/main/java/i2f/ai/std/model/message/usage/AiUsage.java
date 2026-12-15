package i2f.ai.std.model.message.usage;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/15 20:24
 * @desc
 */
@Data
@NoArgsConstructor
public class AiUsage {
    protected Long inputTokens;
    protected Long outputTokens;
    protected Long totalTokens;
}
