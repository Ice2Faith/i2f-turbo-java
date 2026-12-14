package i2f.ai.rest.anthropic.model.data;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:30
 * @desc
 */
@Data
@NoArgsConstructor
public class AnthropicUsage implements BaseMutator<AnthropicUsage> {
    protected Long input_tokens;
    protected Long output_tokens;
    protected Long cache_creation_input_tokens;
    protected Long cache_read_input_tokens;
}
