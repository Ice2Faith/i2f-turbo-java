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
public class OllamaChatRespDto implements BaseMutator<OllamaChatRespDto> {
    protected String model;
    protected String created_at;
    protected OllamaAssistantMessageRespDto message;
    protected String done_reason;
    protected Boolean done;
    protected Long total_duration;
    protected Long load_duration;
    protected Long prompt_eval_count;
    protected Long prompt_eval_duration;
    protected Long eval_count;
    protected Long eval_duration;
    /**
     * 请求失败时 Ollama 返回的错误信息
     */
    protected String error;
}
