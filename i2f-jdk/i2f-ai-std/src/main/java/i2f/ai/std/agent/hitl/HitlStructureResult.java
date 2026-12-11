package i2f.ai.std.agent.hitl;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/11 17:25
 * @desc
 */
@Data
@NoArgsConstructor
public class HitlStructureResult {
    protected Object data;
    protected boolean success;
    protected String message;
}
