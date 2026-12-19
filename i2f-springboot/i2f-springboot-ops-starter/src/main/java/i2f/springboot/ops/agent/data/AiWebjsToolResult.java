package i2f.springboot.ops.agent.data;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Agent 浏览器侧工具预执行结果（基座消息语义）
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 浏览器侧工具预执行结果
 */
@Data
@NoArgsConstructor
public class AiWebjsToolResult {
    /**
     * 工具调用标识
     */
    protected String id;
    /**
     * 预执行结果内容
     */
    protected String content;
}
