package i2f.springboot.ops.agent.service;

import i2f.ai.rest.openai.model.HttpOpenAiModelStreamApi;
import i2f.ai.rest.openai.model.HttpOpenAiStreamAiModel;
import i2f.springboot.ops.agent.data.AgentOperateDto;

/**
 * 请求级模型构建工具（适配基座 {@code HitlRuntimeContext} 模型注入）
 * <p>
 * 每次 /stream 请求根据请求参数构建 {@link HttpOpenAiStreamAiModel}（内部持有独立
 * {@link HttpOpenAiModelStreamApi}），由 {@link AgentChatService} 通过会话级运行期上下文
 * （{@code DelegatingHitlRuntimeContext.withModel(...)}）注入，基座 {@code HitlModelInvoker}
 * 每轮推理通过 {@code agent.resolveRuntime(session).model()} 获取；请求结束随会话丢弃，
 * 实现多会话模型隔离。
 * <p>
 * 消息转换由 {@link i2f.ai.rest.openai.model.OpenAiMessageHelper} 完成：用户文本由
 * {@code AgentMessageConverter} 拼接 &lt;upload_files&gt; 清单，{@code UserMessage.files}
 * 存放图片附件（base64 data-url），转换时组装为图文内容项。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc 每请求模型构建工具
 */
public class AgentModelFactory {

    private AgentModelFactory() {
    }

    /**
     * 根据请求参数构建本次请求使用的流式模型
     *
     * @param req 本次请求参数（提供 meta.baseUrl/apiKey 与 completion.model）
     * @return 独立的流式模型实例
     */
    public static HttpOpenAiStreamAiModel create(AgentOperateDto req) {
        if (req == null) {
            throw new IllegalArgumentException("request must not be null!");
        }
        String baseUrl = req.getMeta() == null ? null : req.getMeta().getBaseUrl();
        String apiKey = req.getMeta() == null ? null : req.getMeta().getApiKey();
        String model = req.getCompletion() == null ? null : req.getCompletion().getModel();
        return create(baseUrl, apiKey, model);
    }

    /**
     * 校验模型配置参数
     */
    protected static void validateConfig(String baseUrl, String model) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("meta.baseUrl must not be blank!");
        }
        if (model == null || model.trim().isEmpty()) {
            throw new IllegalArgumentException("completion.model must not be blank!");
        }
    }

    /**
     * 构建本次请求使用的流式模型
     *
     * @param baseUrl OpenAI 兼容接口基础地址（必填）
     * @param apiKey  接口密钥（可为空）
     * @param model   模型名称（必填）
     * @return 独立的流式模型实例
     */
    public static HttpOpenAiStreamAiModel create(String baseUrl, String apiKey, String model) {
        validateConfig(baseUrl, model);
        HttpOpenAiModelStreamApi streamApi = new HttpOpenAiModelStreamApi();
        streamApi.setBaseUrl(baseUrl.trim());
        streamApi.setApiKey(apiKey);
        streamApi.setModel(model.trim());
        return new HttpOpenAiStreamAiModel(streamApi);
    }
}