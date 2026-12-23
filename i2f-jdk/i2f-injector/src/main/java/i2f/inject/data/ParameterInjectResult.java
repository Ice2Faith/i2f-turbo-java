package i2f.inject.data;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/23 15:40
 * @desc
 */
@Data
@NoArgsConstructor
public class ParameterInjectResult {
    protected boolean needInject;
    protected Object[] args;
}
