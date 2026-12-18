package i2f.springboot.ops.agent.data;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * Agent 对话请求载荷（基座消息语义）
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 对话请求载荷
 */
@Data
@NoArgsConstructor
public class AiCompletionVo {
    protected String model;
    protected boolean stream;
    protected List<AiMessageVo> messages;
    protected List<Map<String, Object>> tools;
    protected Map<String, Object> stream_options;
}
