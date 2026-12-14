package i2f.ai.std.agent.hitl;

import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/12/7 10:01
 * @desc
 */
@Data
@NoArgsConstructor
public class HitlAgentResponse implements BaseMutator<HitlAgentResponse> {
    protected List<HitlMessage> messageList;
    protected List<ToolDefinition> toolList;
    protected HitlAgentContext context;
    protected String runStatus;

    public static interface RunStatus {
        String finish = "finish";
        String interrupted = "interrupted";
        String error = "error";

        String approval = "approval";
        String limited = "limited";

        String summary_done = "summary_done";
    }

    public HitlMessage last() {
        if (messageList == null || messageList.isEmpty()) {
            return null;
        }
        return messageList.get(messageList.size() - 1);
    }

    public HitlStructureResult structureResult() {
        if (context == null) {
            return null;
        }
        return context.getStructureResult();
    }
}
