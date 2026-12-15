package i2f.extension.ai.langchain4j8.model;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.output.TokenUsage;
import i2f.ai.std.agent.AiAgent;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.extension.ai.langchain4j8.tool.Langchain4j8ToolDefinition;
import i2f.extension.ai.langchain4j8.tool.Langchain4j8ToolHelper;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * @author Ice2Faith
 * @date 2026/3/25 17:44
 * @desc
 */
@Data
@NoArgsConstructor
public class Langchain4j8Model implements AiModel {
    protected ChatLanguageModel chatModel;

    public Langchain4j8Model(ChatLanguageModel chatModel) {
        this.chatModel = chatModel;
    }

    public static AiAgent agent(Langchain4j8Model model) {
        return new AiAgent()
                .model(model)
                .jsonSerializer(Langchain4j8JsonSerializer.INSTANCE);
    }

    public static Langchain4j8OpenAiModel.OpenAiBuilder openai() {
        return new Langchain4j8OpenAiModel.OpenAiBuilder();
    }

    @Override
    public AssistantMessage generate(AiRequest req) {
        List<ChatMessage> messageList = new ArrayList<>();
        List<i2f.ai.std.model.message.AiMessage> rawMessage = req.getMessageList();
        for (i2f.ai.std.model.message.AiMessage rawItem : rawMessage) {
            if (rawItem instanceof UserMessage) {
                UserMessage rawMsg = (UserMessage) rawItem;
                dev.langchain4j.data.message.UserMessage item = null;
                if (rawMsg.getRawMessage() instanceof dev.langchain4j.data.message.UserMessage) {
                    item = (dev.langchain4j.data.message.UserMessage) rawMsg.getRawMessage();
                } else {
                    item = new dev.langchain4j.data.message.UserMessage(rawMsg.text());
                }
                rawMsg.setRawMessage(item);
                messageList.add(item);
            } else if (rawItem instanceof SystemMessage) {
                SystemMessage rawMsg = (SystemMessage) rawItem;
                dev.langchain4j.data.message.SystemMessage item = null;
                if (rawMsg.getRawMessage() instanceof dev.langchain4j.data.message.SystemMessage) {
                    item = (dev.langchain4j.data.message.SystemMessage) rawMsg.getRawMessage();
                } else {
                    item = new dev.langchain4j.data.message.SystemMessage(rawMsg.text());
                }
                rawMsg.setRawMessage(item);
                messageList.add(item);
            } else if (rawItem instanceof ToolMessage) {
                ToolMessage rawMsg = (ToolMessage) rawItem;
                dev.langchain4j.data.message.ToolExecutionResultMessage item = null;
                if (rawMsg.getRawMessage() instanceof dev.langchain4j.data.message.ToolExecutionResultMessage) {
                    item = (dev.langchain4j.data.message.ToolExecutionResultMessage) rawMsg.getRawMessage();
                } else {
                    item = new dev.langchain4j.data.message.ToolExecutionResultMessage(rawMsg.getId(), rawMsg.getRequest().getName(), rawMsg.text());
                }
                rawMsg.setRawMessage(item);
                messageList.add(item);
            } else if (rawItem instanceof AssistantMessage) {
                AssistantMessage rawMsg = (AssistantMessage) rawItem;
                dev.langchain4j.data.message.AiMessage item = null;
                if (rawMsg.getRawMessage() instanceof dev.langchain4j.data.message.AiMessage) {
                    item = (dev.langchain4j.data.message.AiMessage) rawMsg.getRawMessage();
                } else {
                    String text = rawMsg.getText();
                    List<ToolCallRequest> rawToolCallList = rawMsg.getToolCallRequestList();
                    List<ToolExecutionRequest> toolExecList = new ArrayList<>();
                    if (rawToolCallList != null && !rawToolCallList.isEmpty()) {
                        for (ToolCallRequest rawCall : rawToolCallList) {
                            ToolExecutionRequest request = null;
                            if (rawCall.getRawRequest() instanceof ToolExecutionRequest) {
                                request = (ToolExecutionRequest) rawCall.getRawRequest();
                            } else {
                                request = ToolExecutionRequest.builder()
                                        .id(rawCall.getId())
                                        .name(rawCall.getName())
                                        .arguments(rawCall.getArguments())
                                        .build();
                            }
                            rawCall.setRawRequest(request);
                            toolExecList.add(request);
                        }
                    }

                    if (text != null && !toolExecList.isEmpty()) {
                        item = new dev.langchain4j.data.message.AiMessage(text, toolExecList);
                    } else if (!toolExecList.isEmpty()) {
                        item = new dev.langchain4j.data.message.AiMessage(toolExecList);
                    } else {
                        item = new dev.langchain4j.data.message.AiMessage(text);
                    }
                    rawMsg.setRawMessage(item);
                }
                messageList.add(item);
            }
        }

        List<Langchain4j8ToolDefinition> toolList = new ArrayList<>();
        List<ToolDefinition> toolRawList = req.getToolList();

        for (ToolDefinition item : toolRawList) {
            toolList.add(Langchain4j8ToolHelper.fromRaw(item));
        }

        Response<AiMessage> resp = chatModel.generate(
                messageList,
                Langchain4j8ToolHelper.convertTools(toolList)
        );

        AssistantMessage ret = new AssistantMessage();
        FinishReason finishReason = resp.finishReason();
        AiMessage message = resp.content();

        ret.setRawMessage(message);
        ret.setFinishReason(finishReason == FinishReason.TOOL_EXECUTION ? AssistantMessage.FinishReason.TOOL_CALL : AssistantMessage.FinishReason.STOP);
        ret.setText(message.text());
        ret.setUsage(new AiUsage());

        TokenUsage usage = resp.tokenUsage();
        if (usage != null) {
            ret.getUsage().setInputTokens(int2long(usage.inputTokenCount()));
            ret.getUsage().setOutputTokens(int2long(usage.outputTokenCount()));
            ret.getUsage().setTotalTokens(int2long(usage.totalTokenCount()));
        }

        List<ToolExecutionRequest> toolExecutionRequests = message.toolExecutionRequests();
        if (toolExecutionRequests != null && !toolExecutionRequests.isEmpty()) {
            List<ToolCallRequest> list = new ArrayList<>();
            for (ToolExecutionRequest item : toolExecutionRequests) {
                ToolCallRequest vo = new ToolCallRequest();
                vo.setId(item.id());
                vo.setName(item.name());
                vo.setArguments(item.arguments());
                vo.setRawRequest(item);
                list.add(vo);
            }
            ret.setToolCallRequestList(list);
        }

        return ret;
    }

    public static Long int2long(Integer val) {
        if (val == null) {
            return null;
        }
        return (long) (int) val;
    }
}
