package i2f.ai.rest.openai.model;

import i2f.ai.rest.openai.model.data.*;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.mutator.BaseMutator;
import i2f.net.http.consts.HttpMethodConstants;
import i2f.net.http.data.HttpHeaders;
import i2f.net.http.rest.IRestClient;
import i2f.net.http.rest.data.RestHttpRequest;
import i2f.net.http.rest.data.RestHttpResponse;
import i2f.net.http.rest.impl.HttpProcessorRestClient;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/6/24 20:33
 * @desc
 */
@Data
@NoArgsConstructor
public class HttpOpenAiAiModel implements AiModel, BaseMutator<HttpOpenAiAiModel> {
    protected IRestClient restClient = new HttpProcessorRestClient();
    protected String baseUrl;
    protected String apiKey;
    protected String model;

    public String getChatCompletionsUrl() {
        String ret = baseUrl;
        if (ret.endsWith("/")) {
            ret = ret.substring(0, ret.length() - 1);
        }
        return ret + "/chat/completions";
    }


    @Override
    public AssistantMessage generate(AiRequest req) {

        OpenAiCompletionReqDto reqDto = convertRequest(req);

        OpenAiCompletionRespDto resp = completion(reqDto);

        AssistantMessage ret = convertResult(resp);
        return ret;
    }

    protected AssistantMessage convertResult(OpenAiCompletionRespDto resp) {
        List<OpenAiCompletionChoice> choiceList = resp.getChoices();
        OpenAiCompletionChoice choice = choiceList.get(0);

        OpenAiAssistantMessageRespDto message = choice.getMessage();
        OpenAiCompletionUsage usage = resp.getUsage();
        AssistantMessage ret = OpenAiMessageHelper.fromOpenAiAssistantMessage(message, usage);
        return ret;
    }

    protected OpenAiCompletionReqDto convertRequest(AiRequest req) {
        OpenAiCompletionReqDto reqDto = OpenAiMessageHelper.toOpenAiCompletionReqDto(req);
        reqDto.setModel(model);
        return reqDto;
    }

    public OpenAiCompletionRespDto completion(OpenAiCompletionReqDto req) {
        try {
            // 不开启流
            req.setStream(null);
            req.setStream_options(null);

            Map<String, Object> reqMap = OpenAiMessageHelper.toOpenAiTransportCompletionData(req);

            RestHttpResponse<OpenAiCompletionRespDto> resp = restClient.rest(new RestHttpRequest().toMutator()
                            .set(u -> u::setUrl, getChatCompletionsUrl())
                            .set(u -> u::setMethod, HttpMethodConstants.POST)
                            .set(u -> u::setHeaders, HttpHeaders.create()
                                    .apply(headers -> {
                                        if (apiKey != null && !apiKey.isEmpty()) {
                                            headers.add("Authorization", "Bearer " + apiKey);
                                        }
                                    })
                            )
                            .set(u -> u::setBody, reqMap)
                            .done(),
                    OpenAiCompletionRespDto.class);
            OpenAiCompletionRespDto ret = resp.getBody();
            return ret;
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }
}
