# 11 事件可观测性

## 机制

- `session.onEvent(Consumer<HitlAgentEvent>)` / `offEvent` 订阅,`fireEvent` 发射;
- 事件对象 `HitlAgentEvent` 携带 `type`(类型)、`data`(载荷)、`seq`(会话内从 1 递增)、`timestamp`(毫秒),可作时序/审计依据;
- **同步同线程分发**:事件在驱动线程内即时发射,前端可逐条渲染;
- **消费者异常隔离**:单个订阅者异常不影响其他订阅者与主流程。

命名规则:`echo_` 前缀 = 回显类(渲染/审计/调试),`action_` 前缀 = 控制类(驱动交互)。

## 事件全表

### 回显类(echo_ / 工具 / 消息)

| 事件                     | data                     | 时机                                            |
|------------------------|--------------------------|-----------------------------------------------|
| `echo_progress`        | String                   | 驱动阶段进度文本                                      |
| `echo_system_inject`   | HitlMessage(system)      | 系统消息动态注入(技能推荐/主动 RAG 等)                       |
| `echo_skill`           | HitlMessage(system)      | 技能清单注入                                        |
| `echo_dynamic_tool`    | HitlMessage(system)      | LRU 动态工具说明注入                                  |
| `echo_lru_tools`       | List&lt;String&gt;       | 模型调用前回显 LRU 工具名列表                             |
| `definition_tool`      | ToolDefinition           | 本轮暴露给模型的工具定义(逐个)                              |
| `request_tool`         | ToolCallRequest          | assistant 携带 tool_calls 时逐个发射                 |
| `echo_tool`            | HitlMessage(tool)        | 工具结果(含拒绝/超时/异常/限额占位)回填历史时                     |
| `tool`                 | HitlMessage(tool)        | tool 消息进入历史时                                  |
| `assistant`            | HitlMessage(assistant)   | 模型返回消息进入历史时                                   |
| `echo_interject`       | HitlMessage              | 待投递消息在安全边界写入历史前(先回显后入列)                       |
| `echo_recycle_map`     | Map&lt;String,String&gt; | 历史回收后 recycleMap 变化时                          |
| `echo_request_payload` | AiRequest                | 模型调用前回显请求载荷(需 `ctx.enableEchoRequestPayload`) |
| `echo_assistant_delta` | AssistantMessageChunk    | 流式增量(打字机效果),仅 StreamAiModel 发射                |
| `echo_error`           | String                   | 驱动/推理异常(异常类 + 消息)                             |
| `echo_usage`           | —                        | 预留;usage 由 assistant 消息的 usage 字段携带           |

### 控制类(action_)

| 事件                         | data                          | 时机                           |
|----------------------------|-------------------------------|------------------------------|
| `action_run_status`        | String(状态值)                   | runStatus 变更                 |
| `action_approval_required` | Map(toolCalls + 预置 approvals) | 本轮存在需审批的工具调用,会话在 approval 暂停 |
| `action_summary_done`      | HitlMessage(assistant 总结)     | 总结轮完成且历史已重组                  |

## 典型场景

| 场景    | 事件组合                                                                                                             |
|-------|------------------------------------------------------------------------------------------------------------------|
| 打字机前端 | `echo_assistant_delta`(逐片渲染)→ `assistant`(以完整消息为准)                                                               |
| 审批交互  | `action_run_status(approval)` → `action_approval_required` → 人工 `resolveApproval` → `action_run_status(running)` |
| 工具可视化 | `definition_tool`(可用工具)→ `request_tool`(请求)→ `echo_tool`(结果)                                                     |
| 注入可视化 | `echo_system_inject` / `echo_skill` / `echo_dynamic_tool` / `echo_lru_tools`                                     |
| 调试    | `echo_request_payload`(模型入参)、`echo_progress`(阶段)、`echo_error`(异常)                                                |
| 长会话审计 | `echo_recycle_map`(回收)、`action_summary_done`(总结)                                                                 |

审批交互事件时序:

```mermaid
sequenceDiagram
    participant AGENT as "HitlAgent"
    participant UI as "前端订阅者"
    participant HUMAN as "人工"

    AGENT->>UI: "action_run_status(running)"
    AGENT->>UI: "action_approval_required(toolCalls + approvals)"
    UI->>HUMAN: 展示审批弹窗
    HUMAN->>AGENT: "resolveApproval(session, approvals)"
    AGENT->>UI: "action_run_status(running)"
    AGENT->>UI: "echo_tool(工具结果回显)"
    AGENT->>UI: "assistant(完整回复)"
```

## 示例

```java
HitlAgentSession session = agent.createSession(new HitlRequest(), new HitlAgentContext());
session.

onEvent(event ->System.out.

println("["+event.getType() +"] "+event.

getData()));
```

会话事件消费者属会话数据面,随会话序列化/恢复仍可续订或重订。
