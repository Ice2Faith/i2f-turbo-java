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
    protected String name;
    protected String description;
    protected List<String> parameterNames;
    protected Set<String> tags;
    protected String bindMethod;
    protected String bindClass;
}
