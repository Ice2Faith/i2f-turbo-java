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
public class OllamaChatReqDto implements BaseMutator<OllamaChatReqDto> {
    protected String model;
    protected List<OllamaMessage> messages;
    protected List<OllamaToolsDefinition> tools;
    /**
     * Ollama 的 /api/chat 默认 stream=true，非流式响应必须显式设置为 false，流式响应设置为 true
     */
    protected Boolean stream = Boolean.FALSE;
}
