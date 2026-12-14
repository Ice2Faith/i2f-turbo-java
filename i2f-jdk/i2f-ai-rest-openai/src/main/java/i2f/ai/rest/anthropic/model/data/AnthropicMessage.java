package i2f.ai.rest.anthropic.model.data;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:30
 * @desc Anthropic Messages 协议中 role 仅支持 user 和 assistant，且 tool_result 作为 user 消息的 content block
 */
@Data
@NoArgsConstructor
public class AnthropicMessage implements BaseMutator<AnthropicMessage> {
    protected String role;
    /**
     * 使用 Map 构建 content block，避免 null 字段被序列化为 null 触发 Anthropic 严格字段校验
     */
    protected List<Map<String, Object>> content;

    public AnthropicMessage(String role, List<Map<String, Object>> content) {
        this.role = role;
        this.content = content;
    }
}
