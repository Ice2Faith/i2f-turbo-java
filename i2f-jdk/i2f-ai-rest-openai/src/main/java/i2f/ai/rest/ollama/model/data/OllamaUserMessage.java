package i2f.ai.rest.ollama.model.data;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:19
 * @desc
 */
@Data
@NoArgsConstructor
public class OllamaUserMessage implements OllamaMessage, BaseMutator<OllamaUserMessage> {
    protected final String role = OllamaConsts.USER;
    protected String content;

    public OllamaUserMessage(String content) {
        this.content = content;
    }

    @Override
    public String role() {
        return role;
    }

    @Override
    public String content() {
        return content;
    }
}
