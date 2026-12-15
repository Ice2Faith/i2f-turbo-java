package i2f.ai.std.agent.hitl.test;

import i2f.ai.std.agent.hitl.event.HitlAgentEvent;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import lombok.Getter;

import java.util.ArrayList;
import java.util.List;

/**
 * 流式打字机增量输出器：按 think / content 步骤切换输出分割行
 * <p>
 * 状态机：初始 {@code step = currStep = "start"}；
 * 当增量分片包含 thinking 时 {@code currStep = "think"}，包含 text 时 {@code currStep = "content"}；
 * 每次 {@code currStep != step} 时输出当前步骤分割行并推进 step，随后原样输出增量内容：
 * <pre>
 * ============
 * think ...
 * </pre>
 * 模型通常先输出 think 再输出正文 content，因此可通过分割行区分思考内容与正文内容。
 *
 * @author Ice2Faith
 * @date 2026/12/15
 * @desc 流式增量 think/content 分步打印机
 */
public class StreamStepPrinter {
    public static final String STEP_START = "start";
    public static final String STEP_THINK = "think";
    public static final String STEP_CONTENT = "content";

    @Getter
    protected String step = STEP_START;
    @Getter
    protected String currStep = STEP_START;

    /**
     * 当前是否处于未换行的打字机输出行中
     */
    protected boolean lineOpen = false;
    @Getter
    protected int deltaCount = 0;
    @Getter
    protected final List<String> stepHistory = new ArrayList<>();
    protected final StringBuilder thinkingBuilder = new StringBuilder();
    protected final StringBuilder contentBuilder = new StringBuilder();

    /**
     * 消费事件：仅处理 echo_assistant_delta 打字机增量事件，其余事件忽略
     */
    public void accept(HitlAgentEvent event) {
        if (event == null || !HitlAgentEventType.ECHO_ASSISTANT_DELTA.equals(event.getType())) {
            return;
        }
        Object data = event.getData();
        if (!(data instanceof AssistantMessageChunk)) {
            return;
        }
        AssistantMessageChunk chunk = (AssistantMessageChunk) data;
        deltaCount++;

        // 先处理思考增量：currStep=think，步骤变化时输出分割行
        String thinking = chunk.getThinking();
        if (thinking != null && !thinking.isEmpty()) {
            currStep = STEP_THINK;
            switchStepIfChanged();
            System.out.print(thinking);
            thinkingBuilder.append(thinking);
            lineOpen = true;
        }

        // 再处理正文增量：currStep=content，步骤变化时输出分割行
        String content = chunk.getText();
        if (content != null && !content.isEmpty()) {
            currStep = STEP_CONTENT;
            switchStepIfChanged();
            System.out.print(content);
            contentBuilder.append(content);
            lineOpen = true;
        }

        if (lineOpen) {
            System.out.flush();
        }
    }

    /**
     * 步骤发生变化时输出分割行：{@code ============\n currStep ...\n}
     */
    protected void switchStepIfChanged() {
        if (currStep.equals(step)) {
            return;
        }
        step = currStep;
        stepHistory.add(currStep);
        finishLine();
        System.out.println("============");
        System.out.println(currStep + " ...");
    }

    /**
     * 结束当前未换行的打字机输出行（幂等），用于打字机内容与后续事件日志之间换行
     */
    public void finishLine() {
        if (!lineOpen) {
            return;
        }
        System.out.println();
        lineOpen = false;
    }

    /**
     * 累加的思考增量文本（派生汇总值）
     */
    public String getThinking() {
        return thinkingBuilder.toString();
    }

    /**
     * 累加的正文增量文本（派生汇总值）
     */
    public String getText() {
        return contentBuilder.toString();
    }
}
