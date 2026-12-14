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
public class AnthropicError implements BaseMutator<AnthropicError> {
    protected String type;
    protected String message;
}
