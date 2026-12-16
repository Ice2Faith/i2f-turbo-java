package i2f.ai.rest.openai.model;


import i2f.ai.rest.openai.model.data.*;
import i2f.ai.rest.openai.model.data.chunk.OpenAiCompletionChoiceChunk;
import i2f.ai.rest.openai.model.data.chunk.OpenAiCompletionChunkRespDto;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.usage.AiUsage;
import i2f.ai.std.model.stream.StreamAiModel;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.ai.std.model.stream.data.ToolCallRequestChunk;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.reference.Reference;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * @author Ice2Faith
 * @date 2026/12/15 17:04
 * @desc
 */
@Data
@NoArgsConstructor
public class HttpOpenAiStreamAiModel implements StreamAiModel {
    protected HttpOpenAiModelStreamApi streamApi;

    public HttpOpenAiStreamAiModel(HttpOpenAiModelStreamApi streamApi) {
        this.streamApi = streamApi;
    }

    @Override
    public void stream(AiRequest req, Consumer<Reference<AssistantMessageChunk>> consumer) {
        OpenAiCompletionReqDto reqDto = new OpenAiCompletionReqDto();
        // 不开启流
        reqDto.setStream(true);
        reqDto.setStream_options(null);
        reqDto.setModel(streamApi.getModel());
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

        streamApi.completionSse(reqDto, ref -> {
            if (ref.isFinish()) {
                consumer.accept(Reference.finish());
                return;
            }
            OpenAiCompletionChunkRespDto dto = ref.get();

            AssistantMessageChunk chunk = new AssistantMessageChunk();

            chunk.setToolCallRequestList(null);
            chunk.setUsage(new AiUsage());

            List<OpenAiCompletionChoiceChunk> choices = dto.getChoices();
            if (choices != null && !choices.isEmpty()) {
                OpenAiCompletionChoiceChunk choice = choices.get(0);
                for (OpenAiCompletionChoiceChunk item : choices) {
                    if (item.getIndex() == 0) {
                        choice = item;
                        break;
                    }
                }

                OpenAiAssistantMessageRespDto delta = choice.getDelta();

                chunk.setText(delta.getContent());
                chunk.setThinking(delta.getReasoning_content());
                chunk.setFinishReason(choice.getFinish_reason());

                List<OpenAiToolCall> toolCalls = delta.getTool_calls();
                if (toolCalls != null && !toolCalls.isEmpty()) {
                    for (OpenAiToolCall call : toolCalls) {
                        ToolCallRequestChunk item = new ToolCallRequestChunk();
                        item.setIndex(call.getIndex());
                        item.setId(call.getId());

                        OpenAiToolCallFunction func = call.getFunction();

                        if (func != null) {
                            item.setName(func.getName());
                            item.setArguments(func.getArguments());
                        }

                        if (chunk.getToolCallRequestList() == null) {
                            chunk.setToolCallRequestList(new ArrayList<>());
                        }
                        chunk.getToolCallRequestList().add(item);
                    }
                }
            }



            if (dto.getUsage() != null) {
                chunk.getUsage().setInputTokens(dto.getUsage().getPrompt_tokens());
                chunk.getUsage().setOutputTokens(dto.getUsage().getCompletion_tokens());
                chunk.getUsage().setTotalTokens(dto.getUsage().getTotal_tokens());
            }

            consumer.accept(Reference.of(chunk));
        });
    }
}
