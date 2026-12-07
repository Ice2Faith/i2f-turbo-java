package i2f.ai.std.agent.hitl.tool;

import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/7 11:08
 * @desc
 */
@Data
@NoArgsConstructor
public class HitlToolPreCalledResult implements BaseMutator<HitlToolPreCalledResult> {
    protected String id;
    protected String content;
}
