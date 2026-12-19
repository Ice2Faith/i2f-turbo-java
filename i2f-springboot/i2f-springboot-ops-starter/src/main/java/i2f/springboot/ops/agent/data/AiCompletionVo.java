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
    /**
     * 模型名称
     */
    protected String model;
    /**
     * 是否流式输出
     */
    protected boolean stream;
    /**
     * 前端携带的会话消息列表
     */
    protected List<AiMessageVo> messages;
    /**
     * 前端声明的工具列表
     */
    protected List<Map<String, Object>> tools;
    /**
     * 流式选项
     */
    protected Map<String, Object> stream_options;
}
