package i2f.extension.ai.dashscope.model;

import com.alibaba.dashscope.aigc.multimodalconversation.*;
import com.alibaba.dashscope.common.Message;
import com.alibaba.dashscope.common.MultiModalMessage;
import com.alibaba.dashscope.common.Role;
import com.alibaba.dashscope.tools.ToolCallBase;
import com.alibaba.dashscope.tools.ToolCallFunction;
import i2f.ai.std.agent.AiAgent;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.extension.ai.dashscope.impl.DashScopeAi;
import i2f.extension.ai.dashscope.tool.DashScopeToolDefinition;
import i2f.extension.ai.dashscope.tool.DashScopeToolHelper;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.*;

/**
 * @author Ice2Faith
 * @date 2026/3/27 10:41
 * @desc
 */
@Data
@NoArgsConstructor
public class DashScopeMultiModel implements AiModel {
    public static final String TOOL_CALLS = "tool_calls";
    public static final String CONTENT_TYPE_TEXT = "text";
    protected MultiModalConversation gen = new MultiModalConversation();
    protected String apiKey;
    protected String model = DashScopeAi.DEFAULT_MODEL;

    public static AiAgent agent(DashScopeMultiModel model) {
        return new AiAgent()
                .model(model)
                .jsonSerializer(DashScopeJsonSerializer.INSTANCE);
    }

    public DashScopeMultiModel gen(MultiModalConversation gen) {
        this.gen = gen;
        return this;
    }

    public DashScopeMultiModel apiKey(String apiKey) {
        this.apiKey = apiKey;
        return this;
    }

    public DashScopeMultiModel model(String model) {
        this.model = model;
        return this;
    }

    public static <T> List<T> listOf(T... args) {
        return new ArrayList<>(Arrays.asList(args));
    }

    public static Map<String, Object> mapOf(String k, Object v) {
        Map<String, Object> ret = new HashMap<>();
        ret.put(k, v);
        return ret;
    }

    public static Map.Entry<String, Object> entryOf(String k, Object v) {
        return new AbstractMap.SimpleEntry<>(k, v);
    }

    public static Map<String, Object> mapOf(Map.Entry<String, Object>... args) {
        Map<String, Object> ret = new HashMap<>();
        for (Map.Entry<String, Object> entry : args) {
            ret.put(entry.getKey(), entry.getValue());
        }
        return ret;
    }

    @Override
    public AssistantMessage generate(AiRequest req) {
        List<MultiModalMessage> messageList = new ArrayList<>();
        List<AiMessage> rawMessage = req.getMessageList();
        for (AiMessage rawItem : rawMessage) {
            if (rawItem instanceof UserMessage) {
                UserMessage rawMsg = (UserMessage) rawItem;
                MultiModalMessage item = null;
                if (rawMsg.getRawMessage() instanceof MultiModalMessage) {
                    item = (MultiModalMessage) rawMsg.getRawMessage();
                } else {
                    item = MultiModalMessage.builder()
                            .role(Role.USER.getValue())
                            .content(listOf(mapOf(CONTENT_TYPE_TEXT, rawMsg.text())))
                            .build();
                }
                rawMsg.setRawMessage(item);
                messageList.add(item);
            } else if (rawItem instanceof SystemMessage) {
                SystemMessage rawMsg = (SystemMessage) rawItem;
                MultiModalMessage item = null;
                if (rawMsg.getRawMessage() instanceof Message) {
                    item = (MultiModalMessage) rawMsg.getRawMessage();
                } else {
                    item = MultiModalMessage.builder()
                            .role(Role.SYSTEM.getValue())
                            .content(listOf(mapOf(CONTENT_TYPE_TEXT, rawMsg.text())))
                            .build();
                }
                rawMsg.setRawMessage(item);
                messageList.add(item);
            } else if (rawItem instanceof ToolMessage) {
                ToolMessage rawMsg = (ToolMessage) rawItem;
                MultiModalMessage item = null;
                if (rawMsg.getRawMessage() instanceof MultiModalMessage) {
                    item = (MultiModalMessage) rawMsg.getRawMessage();
                } else {
                    item = MultiModalMessage.builder()
                            .role(Role.TOOL.getValue())
                            .content(listOf(mapOf(CONTENT_TYPE_TEXT, rawMsg.text())))
                            .toolCallId(rawMsg.getId())
                            .build();
                }
                rawMsg.setRawMessage(item);
                messageList.add(item);
            } else if (rawItem instanceof AssistantMessage) {
                AssistantMessage rawMsg = (AssistantMessage) rawItem;
                MultiModalMessage item = null;
                if (rawMsg.getRawMessage() instanceof MultiModalMessage) {
                    item = (MultiModalMessage) rawMsg.getRawMessage();
                } else {
                    List<ToolCallRequest> rawToolCallList = rawMsg.getToolCallRequestList();
                    List<ToolCallBase> toolExecList = new ArrayList<>();
                    if (rawToolCallList != null && !rawToolCallList.isEmpty()) {
                        for (ToolCallRequest rawCall : rawToolCallList) {
                            ToolCallBase request = null;
                            if (rawCall.getRawRequest() instanceof ToolCallBase) {
                                request = (ToolCallBase) rawCall.getRawRequest();
                            } else {
                                ToolCallFunction func = new ToolCallFunction();
                                func.setId(rawCall.getId());
                                func.setType("function");
                                ToolCallFunction.CallFunction cfunc = func.new CallFunction();
                                cfunc.setName(rawCall.getName());
                                cfunc.setArguments(rawCall.getArguments());
                                cfunc.setOutput("json");
                                func.setFunction(cfunc);

                                request = func;
                            }
                            rawCall.setRawRequest(request);
                            toolExecList.add(request);
                        }
                    }

                    item = MultiModalMessage.builder()
                            .role(Role.ASSISTANT.getValue())
                            .content(listOf(mapOf(CONTENT_TYPE_TEXT, rawMsg.text())))
                            .toolCalls(toolExecList)
                            .build();
                    rawMsg.setRawMessage(item);
                }
                messageList.add(item);
            }
        }

        List<DashScopeToolDefinition> toolList = new ArrayList<>();
        List<ToolDefinition> toolRawList = req.getToolList();

        for (ToolDefinition item : toolRawList) {
            toolList.add(DashScopeToolHelper.fromRaw(item));
        }

        MultiModalConversationParam param = MultiModalConversationParam.builder()
                // 若没有配置环境变量，请用百炼API Key将下行替换为：.apiKey("sk-xxx")
                .apiKey(apiKey)
                // 此处以qwen-plus为例，可按需更换模型名称。模型列表：https://help.aliyun.com/zh/model-studio/getting-started/models
                .model(model)
                .messages(messageList)
                .tools(DashScopeToolHelper.convertTools(toolList))
                .n(1) // 只返回一个 choice
                .build();
        MultiModalConversationResult call = null;
        try {
            call = gen.call(param);
        } catch (Exception e) {
            throw new IllegalStateException(e.getMessage(), e);
        }

        AssistantMessage ret = new AssistantMessage();
        ret.setRawMessage(call);
        ret.setUsage(new AiUsage());

        MultiModalConversationUsage usage = call.getUsage();
        if (usage != null) {
            ret.getUsage().setInputTokens(int2long(usage.getInputTokens()));
            ret.getUsage().setOutputTokens(int2long(usage.getOutputTokens()));
            ret.getUsage().setTotalTokens(int2long(usage.getTotalTokens()));
        }


        List<MultiModalConversationOutput.Choice> choices = call.getOutput().getChoices();
        if (choices == null || choices.isEmpty()) {
            ret.setFinishReason(AssistantMessage.FinishReason.STOP);
            ret.setText(call.getOutput().getAudio().getUrl());
            return ret;
        } else {
            List<String> textList = new ArrayList<>();
            List<ToolCallRequest> list = new ArrayList<>();
            for (MultiModalConversationOutput.Choice choice : choices) {
                String reason = choice.getFinishReason();
                MultiModalMessage message = choice.getMessage();
                if (TOOL_CALLS.equals(reason)) {
                    List<ToolCallBase> toolCalls = message.getToolCalls();
                    for (ToolCallBase toolCall : toolCalls) {
                        if (toolCall instanceof ToolCallFunction) {
                            ToolCallFunction callFunction = (ToolCallFunction) toolCall;
                            ToolCallFunction.CallFunction function = callFunction.getFunction();

                            ToolCallRequest vo = new ToolCallRequest();
                            vo.setId(callFunction.getId());
                            vo.setName(function.getName());
                            vo.setArguments(function.getArguments());
                            vo.setRawRequest(callFunction);
                            list.add(vo);
                        }
                    }
                } else {
                    List<Map<String, Object>> contentList = message.getContent();
                    for (Map<String, Object> item : contentList) {
                        Object type = item.get("text");
                        if (type != null) {
                            textList.add(String.valueOf(type));
                        }
                    }
                }
            }

            ret.setToolCallRequestList(list);
            ret.setFinishReason(list.isEmpty() ? AssistantMessage.FinishReason.STOP : AssistantMessage.FinishReason.TOOL_CALL);
            ret.setText(textList.isEmpty() ? "" : String.join("\n\n", textList));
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
