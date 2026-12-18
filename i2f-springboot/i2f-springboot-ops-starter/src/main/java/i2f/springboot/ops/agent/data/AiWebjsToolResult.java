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
    protected String id;
    protected String content;
}
