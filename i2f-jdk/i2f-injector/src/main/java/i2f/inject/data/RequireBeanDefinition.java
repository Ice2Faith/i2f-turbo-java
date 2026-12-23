package i2f.inject.data;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/23 14:18
 * @desc
 */
@Data
@NoArgsConstructor
public class RequireBeanDefinition {
    protected String name;
    protected Class<?> type;
    protected boolean require;
}