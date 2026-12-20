package i2f.ai.std.agent.hitl.internal;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.model.AiModel;
import i2f.ai.std.model.AiRequest;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.stream.StreamAiModel;
import i2f.ai.std.model.stream.core.StreamChunkMergeHelper;
import i2f.ai.std.model.stream.data.AssistantMessageChunk;
import i2f.ai.std.model.stream.data.ToolCallRequestChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 模型推理调用协作组件
 * <p>
 * 统一单轮模型推理入口：普通 {@link AiModel} 走阻塞生成；
 * 若模型实现了 {@link StreamAiModel}，则走流式回调，在推理过程中逐分片发射打字机增量事件，
 * 推理结束后再把全部分片合并为完整 {@link AssistantMessage} 返回，
 * 保证上层历史写入、工具调用审批、事件发射等后续流程与阻塞模式完全一致。
 *
 * @author Ice2Faith
 * @date 2026/12/15
 * @desc 模型推理调用（支持 StreamAiModel 打字机事件输出）
 */
public class HitlModelInvoker {

    protected final HitlAgent agent;

    /**
     * @param agent 所属 Agent，用于按会话解析运行期上下文中的模型
     */
    public HitlModelInvoker(HitlAgent agent) {
        this.agent = agent;
    }

    /**
     * 执行单轮模型推理并返回完整结果
     *
     * @param session  会话数据面，用于发射打字机增量事件
     * @param modelReq 模型请求
     * @return 完整助手消息；流式模式下由全部分片合并得到
     * @throws IllegalStateException 会话生效的运行期上下文中未配置模型（model 为 null）时抛出
     */
    public AssistantMessage invoke(HitlAgentSession session, AiRequest modelReq) {
        AiModel model = agent.resolveRuntime(session).model();
        return invoke(session, model, modelReq, null);
    }

    /**
     * 使用指定模型执行单轮推理并返回完整结果
     *
     * @param session       会话数据面，用于发射打字机增量事件
     * @param model         本次调用使用的模型（可由插件 resolveModel 改写）
     * @param modelReq      模型请求
     * @param chunkListener 流式分片监听器（分片合并前逐个回调），可为 null
     * @return 完整助手消息；流式模式下由全部分片合并得到
     * @throws IllegalStateException model 为 null 时抛出
     */
    public AssistantMessage invoke(HitlAgentSession session, AiModel model, AiRequest modelReq,
                                   Consumer<AssistantMessageChunk> chunkListener) {
        if (model == null) {
            throw new IllegalStateException("model is null, please set model!");
        }
        if (!(model instanceof StreamAiModel)) {
            return model.generate(modelReq);
        }
        return streamInvoke(session, (StreamAiModel) model, modelReq, chunkListener);
    }

    /**
     * 流式推理：监听分片，增量内容实时发射 echo_assistant_delta 打字机事件，结束后合并为完整消息
     */
    protected AssistantMessage streamInvoke(HitlAgentSession session, StreamAiModel streamModel,
                                            AiRequest modelReq, Consumer<AssistantMessageChunk> chunkListener) {
        List<AssistantMessageChunk> chunks = new ArrayList<>();
        // 注意：这里直接调用 stream 而不是 StreamAiModel 默认的 generate，
        // 因为默认 generate 会内部消费分片，无法把中间增量实时暴露给上层 UI
        streamModel.stream(modelReq, ref -> {
            if (ref == null || !ref.isValue()) {
                // finish / nop 等非值引用不参与内容收集
                return;
            }
            AssistantMessageChunk chunk = ref.get();
            if (chunk == null) {
                return;
            }
            chunks.add(chunk);
            // 流式钩子：于分片合并前逐个回调
            if (chunkListener != null) {
                chunkListener.accept(chunk);
            }
            if (hasDeltaContent(chunk)) {
                // 打字机事件：每个携带增量内容的分片同步实时回显
                HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_ASSISTANT_DELTA, chunk);
            }
        });
        // 复用框架分片合并器：文本/思考拼接、工具调用按 index 合并、用量累加
        return StreamChunkMergeHelper.fromChunk(StreamChunkMergeHelper.merge(chunks));
    }

    /**
     * 判断分片是否包含需要打字机展示的增量内容（注意空白字符也是有效增量，不能 trim）
     */
    protected boolean hasDeltaContent(AssistantMessageChunk chunk) {
        if (chunk.getText() != null && !chunk.getText().isEmpty()) {
            return true;
        }
        if (chunk.getThinking() != null && !chunk.getThinking().isEmpty()) {
            return true;
        }
        List<ToolCallRequestChunk> toolCalls = chunk.getToolCallRequestList();
        return toolCalls != null && !toolCalls.isEmpty();
    }
}
