package i2f.ai.rest.openai.model;

import i2f.ai.rest.openai.model.data.*;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.file.AiFile;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.impl.SystemMessage;
import i2f.ai.std.model.message.impl.ToolMessage;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.reflect.ReflectResolver;
import i2f.serialize.str.json.impl.Json2Serializer;

import java.util.*;

/**
 * @author Ice2Faith
 * @date 2026/6/25 15:37
 * @desc
 */
public class OpenAiMessageHelper {
    public static final Json2Serializer json2Serializer = new Json2Serializer();

    public static OpenAiCompletionReqDto toOpenAiCompletionReqDto(AiRequest req) {
        OpenAiCompletionReqDto reqDto = new OpenAiCompletionReqDto();
        // 不开启流
        reqDto.setStream(null);
        reqDto.setStream_options(null);
        reqDto.setModel(null);
        reqDto.setTools(new ArrayList<>());
        reqDto.setMessages(new ArrayList<>());

        List<ToolDefinition> toolList = req.getToolList();
        if (toolList != null) {
            for (ToolDefinition tool : toolList) {
                OpenAiToolsDefinition def = new OpenAiToolsDefinition(tool.getJsonSchema());
                reqDto.getTools().add(def);
            }
        }

        reqDto.getMessages().addAll(OpenAiMessageHelper.toOpenAiMessages(req.getMessageList()));

        return reqDto;
    }

    public static Map<String, Object> toOpenAiTransportCompletionData(OpenAiCompletionReqDto req) {
        // openai 标准有强制的字段校验，因此空字段需要移除掉
        Map<String, Object> reqMap = new HashMap<>();
        ReflectResolver.bean2map(req, reqMap);
        Set<String> removeKeys = new HashSet<>();
        for (Map.Entry<String, Object> entry : reqMap.entrySet()) {
            Object value = entry.getValue();
            if (value == null) {
                removeKeys.add(entry.getKey());
            } else if (value instanceof Collection) {
                Collection<?> col = (Collection<?>) value;
                if (col.isEmpty()) {
                    removeKeys.add(entry.getKey());
                }
            } else if (value instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) value;
                if (map.isEmpty()) {
                    removeKeys.add(entry.getKey());
                }
            }
        }
        for (String key : removeKeys) {
            reqMap.remove(key);
        }
        return reqMap;
    }

    public static List<OpenAiMessage> toOpenAiMessages(List<AiMessage> messageList) {
        List<OpenAiMessage> ret = new ArrayList<>();
        if (messageList == null) {
            return ret;
        }
        for (AiMessage item : messageList) {
            if (item instanceof UserMessage) {
                UserMessage msg = (UserMessage) item;
                ret.add(toOpenAiUserMessage(msg));
            } else if (item instanceof SystemMessage) {
                SystemMessage msg = (SystemMessage) item;
                ret.add(toOpenAiSystemMessage(msg));
            } else if (item instanceof AssistantMessage) {
                AssistantMessage msg = (AssistantMessage) item;
                ret.add(toOpenAiAssistantMessage(msg));
            } else if (item instanceof ToolMessage) {
                ToolMessage msg = (ToolMessage) item;
                ret.add(toOpenAiToolMessage(msg));
            }
        }

        return ret;
    }

    public static OpenAiMessage toOpenAiMessage(AiMessage item) {
        if (item == null) {
            return null;
        }
        if (item instanceof UserMessage) {
            UserMessage msg = (UserMessage) item;
            return toOpenAiUserMessage(msg);
        } else if (item instanceof SystemMessage) {
            SystemMessage msg = (SystemMessage) item;
            return toOpenAiSystemMessage(msg);
        } else if (item instanceof AssistantMessage) {
            AssistantMessage msg = (AssistantMessage) item;
            return toOpenAiAssistantMessage(msg);
        } else if (item instanceof ToolMessage) {
            ToolMessage msg = (ToolMessage) item;
            return toOpenAiToolMessage(msg);
        } else {
            throw new IllegalArgumentException("un-support type: " + item.getClass());
        }
    }

    public static OpenAiMessage toOpenAiUserMessage(UserMessage msg) {
        List<AiFile> files = msg.getFiles();
        if (files != null && !files.isEmpty()) {
            OpenAiRichUserMessage richUser = new OpenAiRichUserMessage(new ArrayList<>());

            String content = msg.text();
            OpenAiUserContentText textContent = new OpenAiUserContentText(content);
            richUser.getContent().add(textContent);


            List<Map<String, Object>> fileList = new ArrayList<>();

            for (AiFile file : files) {
                String fileName = file.getFileName();
                String suffix = "";
                int idx = fileName.lastIndexOf(".");
                if (idx >= 0) {
                    suffix = fileName.substring(idx).toLowerCase();
                }
                if (Arrays.asList(".png", ".jpg", ".jpeg", ".webp", ".bmp").contains(suffix)) {
                    richUser.getContent().add(new OpenAiUserContentImageUrl(file.getUrl()));

                    Map<String, Object> map = new HashMap<>();
                    // 将消息的位置添加到附件内容中，为了模型能够对应图片
                    map.put("imageIndex", richUser.getContent().size());
                    map.put("fileName", file.getFileName());
                    map.put("contentType", file.getContentType());
                    map.put("sizeInBytes", file.getSizeInBytes());
                    map.put("url", file.getUrl());
                    fileList.add(map);
                } else {
                    // todo 其他非图片类型的文件，归集收集处理
                }
            }

            if (!fileList.isEmpty()) {
                // 如果有上传文件，则动态追加到用户消息中
                String appendText = "\n\n<upload_files>\n"
                        + json2Serializer.serialize(fileList)
                        + "\n</upload_files>";
                textContent.setText(textContent + "\n\n" + appendText);
            }
            return richUser;
        }
        return new OpenAiUserMessage(msg.getText());
    }

    public static OpenAiSystemMessage toOpenAiSystemMessage(SystemMessage msg) {
        return new OpenAiSystemMessage(msg.getText());
    }

    public static OpenAiAssistantMessage toOpenAiAssistantMessage(AssistantMessage msg) {
        OpenAiAssistantMessage dto = new OpenAiAssistantMessage(msg.getText());
        dto.setTool_calls(new ArrayList<>());

        List<ToolCallRequest> toolCallRequestList = msg.getToolCallRequestList();
        if (toolCallRequestList != null && !toolCallRequestList.isEmpty()) {
            for (ToolCallRequest toolCallRequest : toolCallRequestList) {
                OpenAiToolCall toolCall = new OpenAiToolCall();
                toolCall.setId(toolCallRequest.getId());
                toolCall.setFunction(new OpenAiToolCallFunction(toolCallRequest.getName(), toolCallRequest.getArguments()));
                dto.getTool_calls().add(toolCall);
            }
        }

        // fix empty tool calls
        if (dto.getTool_calls().isEmpty()) {
            dto.setTool_calls(null);
        }
        return dto;
    }

    public static OpenAiToolMessage toOpenAiToolMessage(ToolMessage msg) {
        return new OpenAiToolMessage(msg.getId(), msg.getText());
    }


    public static List<AiMessage> fromOpenAiMessages(List<OpenAiMessage> messageList) {
        List<AiMessage> ret = new ArrayList<>();
        if (messageList == null) {
            return ret;
        }
        for (OpenAiMessage item : messageList) {
            if (item instanceof OpenAiUserMessage) {
                OpenAiUserMessage msg = (OpenAiUserMessage) item;
                ret.add(fromOpenAiUserMessage(msg));
            }
            if (item instanceof OpenAiRichUserMessage) {
                OpenAiRichUserMessage msg = (OpenAiRichUserMessage) item;
                ret.add(fromOpenAiUserMessage(msg));
            } else if (item instanceof OpenAiSystemMessage) {
                OpenAiSystemMessage msg = (OpenAiSystemMessage) item;
                ret.add(fromOpenAiSystemMessage(msg));
            } else if (item instanceof OpenAiAssistantMessage) {
                OpenAiAssistantMessage msg = (OpenAiAssistantMessage) item;
                ret.add(fromOpenAiAssistantMessage(msg));
            } else if (item instanceof OpenAiToolMessage) {
                OpenAiToolMessage msg = (OpenAiToolMessage) item;
                ret.add(fromOpenAiToolMessage(msg));
            } else if (item instanceof OpenAiAssistantMessageRespDto) {
                OpenAiAssistantMessageRespDto msg = (OpenAiAssistantMessageRespDto) item;
                ret.add(fromOpenAiAssistantMessage(msg, null));
            }
        }

        return ret;
    }

    public static AiMessage fromOpenAiMessage(OpenAiMessage item) {
        if (item == null) {
            return null;
        }
        if (item instanceof OpenAiUserMessage) {
            OpenAiUserMessage msg = (OpenAiUserMessage) item;
            return fromOpenAiUserMessage(msg);
        } else if (item instanceof OpenAiSystemMessage) {
            OpenAiSystemMessage msg = (OpenAiSystemMessage) item;
            return fromOpenAiSystemMessage(msg);
        } else if (item instanceof OpenAiAssistantMessage) {
            OpenAiAssistantMessage msg = (OpenAiAssistantMessage) item;
            return fromOpenAiAssistantMessage(msg);
        } else if (item instanceof OpenAiToolMessage) {
            OpenAiToolMessage msg = (OpenAiToolMessage) item;
            return fromOpenAiToolMessage(msg);
        } else {
            throw new IllegalArgumentException("un-support type: " + item.getClass());
        }
    }

    public static UserMessage fromOpenAiUserMessage(OpenAiUserMessage msg) {
        UserMessage dto = new UserMessage(msg.getContent());
        dto.setRawMessage(msg);
        return dto;
    }

    public static UserMessage fromOpenAiUserMessage(OpenAiRichUserMessage msg) {
        UserMessage dto = new UserMessage();
        List<OpenAiUserContent> content = msg.getContent();
        int fileIndex = 0;
        for (OpenAiUserContent item : content) {
            if (item instanceof OpenAiUserContentText) {
                OpenAiUserContentText text = (OpenAiUserContentText) item;
                dto.setText(text.getText());
            } else if (item instanceof OpenAiUserContentImageUrl) {
                OpenAiUserContentImageUrl image = (OpenAiUserContentImageUrl) item;
                if (dto.getFiles() == null) {
                    dto.setFiles(new ArrayList<>());
                }
                AiFile file = new AiFile();
                file.setUrl(image.getImage_url().getUrl());
                file.setFileName("image-" + (fileIndex++) + ".jpg");
                file.setSizeInBytes(-1);
                file.setContentType("image/jpeg");
                dto.getFiles().add(file);
            }
        }
        dto.setRawMessage(msg);
        return dto;
    }

    public static SystemMessage fromOpenAiSystemMessage(OpenAiSystemMessage msg) {
        SystemMessage dto = new SystemMessage(msg.getContent());
        dto.setRawMessage(msg);
        return dto;
    }

    public static AssistantMessage fromOpenAiAssistantMessage(OpenAiAssistantMessage msg) {
        AssistantMessage dto = new AssistantMessage(msg.getContent());
        dto.setRawMessage(msg);
        dto.setFinishReason(AssistantMessage.FinishReason.STOP);
        dto.setToolCallRequestList(new ArrayList<>());
        dto.setUsage(null);

        List<OpenAiToolCall> toolCallRequestList = msg.getTool_calls();
        if (toolCallRequestList != null && !toolCallRequestList.isEmpty()) {
            dto.setFinishReason(AssistantMessage.FinishReason.TOOL_CALL);

            for (OpenAiToolCall toolCallRequest : toolCallRequestList) {
                ToolCallRequest toolCall = new ToolCallRequest();
                toolCall.setId(toolCallRequest.getId());
                toolCall.setName(toolCallRequest.getFunction().getName());
                toolCall.setArguments(toolCallRequest.getFunction().getArguments());
                toolCall.setRawRequest(toolCallRequest);
                dto.getToolCallRequestList().add(toolCall);
            }
        }
        return dto;
    }

    public static AssistantMessage fromOpenAiAssistantMessage(OpenAiAssistantMessageRespDto msg, OpenAiCompletionUsage usage) {
        AssistantMessage dto = new AssistantMessage(msg.getContent());
        dto.setThinking(msg.getReasoning_content());
        dto.setRawMessage(msg);
        dto.setFinishReason(AssistantMessage.FinishReason.STOP);
        dto.setToolCallRequestList(new ArrayList<>());
        dto.setUsage(new AiUsage());

        if (usage != null) {
            dto.getUsage().setInputTokens(usage.getPrompt_tokens());
            dto.getUsage().setOutputTokens(usage.getCompletion_tokens());
            dto.getUsage().setTotalTokens(usage.getTotal_tokens());
        }

        List<OpenAiToolCall> toolCallRequestList = msg.getTool_calls();
        if (toolCallRequestList != null && !toolCallRequestList.isEmpty()) {
            dto.setFinishReason(AssistantMessage.FinishReason.TOOL_CALL);

            for (OpenAiToolCall toolCallRequest : toolCallRequestList) {
                ToolCallRequest toolCall = new ToolCallRequest();
                toolCall.setId(toolCallRequest.getId());
                toolCall.setName(toolCallRequest.getFunction().getName());
                toolCall.setArguments(toolCallRequest.getFunction().getArguments());
                toolCall.setRawRequest(toolCallRequest);
                dto.getToolCallRequestList().add(toolCall);
            }
        }
        return dto;
    }

    public static ToolMessage fromOpenAiToolMessage(OpenAiToolMessage msg) {
        ToolMessage dto = new ToolMessage(msg.getTool_call_id(), msg.getContent());
        dto.setRawMessage(msg);
        return dto;
    }
}
