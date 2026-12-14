package i2f.ai.rest.ollama.model.data;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:19
 * @desc
 */
@Data
@NoArgsConstructor
public class OllamaAssistantMessageRespDto implements OllamaMessage, BaseMutator<OllamaAssistantMessageRespDto> {
    protected final String role = OllamaConsts.ASSISTANT;
    protected String content;
    protected String thinking;
    protected List<OllamaToolCall> tool_calls;

    public OllamaAssistantMessageRespDto(String content) {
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
