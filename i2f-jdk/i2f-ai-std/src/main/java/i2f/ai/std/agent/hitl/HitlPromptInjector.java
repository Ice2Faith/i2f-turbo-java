package i2f.ai.std.agent.hitl;

import java.util.List;

/**
 * 会话级额外系统提示词注入器
 * <p>
 * 在每轮模型推理构建请求时回调，用于向本轮模型请求注入额外的临时系统提示词；
 * 注入内容不会写入 Session 历史，由上下文注入器统一前置为 SystemMessage 并发射
 * {@code echo_system_inject} 事件。注入位置位于内置技能/工具/RAG 系统提示词之后
 * （更靠近对话消息），适合随会话或请求动态变化的补充内容。
 * 调用方可通过 {@link HitlAgentSession#setPromptInjector(HitlPromptInjector)} 设置，
 * 可结合会话历史、extensions、运行状态等决定本轮是否注入以及注入内容。
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc 会话级额外系统提示词注入器
 */
@FunctionalInterface
public interface HitlPromptInjector {
    /**
     * 生成本轮需要注入的额外系统提示词列表
     *
     * @param session 当前会话
     * @return 系统提示词列表；为 null 或空表示本轮不注入，空白项会被忽略
     */
    List<String> inject(HitlAgentSession session);
}
