package i2f.ai.std.agent.hitl;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * HitlAgent 结构化输出结果
 * <p>
 * 由模型调用结构化临时工具后写入会话，最终经 {@code session.structureResult()} 读取；
 * {@code data} 为按结构类型解析出的原始结果对象，{@code success} 标识解析/调用是否成功，
 * {@code message} 为失败时的原因说明。
 *
 * @author Ice2Faith
 * @date 2026/12/11 17:25
 * @desc 结构化输出结果
 */
@Data
@NoArgsConstructor
public class HitlStructureResult {
    /**
     * 结构化结果数据（具体类型由 structureResultType 决定，可能为 null）
     */
    protected Object data;
    /**
     * 是否成功得到结构化结果
     */
    protected boolean success;
    /**
     * 失败原因或附加说明（成功时可为 null）
     */
    protected String message;
}
