package i2f.springboot.ops.agent.data;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Set;

/**
 * Agent 工具定义展示 DTO（前端审批弹窗展示用）
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Agent 工具定义展示 DTO
 */
@Data
@NoArgsConstructor
public class AiToolDefinitionDto {
    /**
     * 工具名称
     */
    protected String name;
    /**
     * 工具描述
     */
    protected String description;
    /**
     * 参数名称列表
     */
    protected List<String> parameterNames;
    /**
     * 工具标签集合
     */
    protected Set<String> tags;
    /**
     * 工具绑定的方法签名
     */
    protected String bindMethod;
    /**
     * 工具绑定的类名
     */
    protected String bindClass;
}
