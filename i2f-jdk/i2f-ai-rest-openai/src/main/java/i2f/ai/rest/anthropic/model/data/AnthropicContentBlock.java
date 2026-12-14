package i2f.ai.rest.anthropic.model.data;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/12/14 23:30
 * @desc Anthropic 响应中的 content block（包含 text / thinking / tool_use 等类型字段）
 */
@Data
@NoArgsConstructor
public class AnthropicContentBlock implements BaseMutator<AnthropicContentBlock> {
    protected String type;

    /**
     * type=text 时的文本内容
     */
    protected String text;

    /**
     * type=thinking 时的思考内容及签名
     */
    protected String thinking;
    protected String signature;

    /**
     * type=tool_use 时的工具调用信息
     */
    protected String id;
    protected String name;
    protected Map<String, Object> input;
}
