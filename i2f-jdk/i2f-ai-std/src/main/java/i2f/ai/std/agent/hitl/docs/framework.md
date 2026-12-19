# HitlAgent 通用 Agent 底座 —— 框架设计

> 所在模块：`i2f-jdk/i2f-ai-std`，包路径：`i2f.ai.std.agent.hitl`
> 关联文档：[plan.md](./plan.md)（需求与设计）、[quickstart.md](./quickstart.md)（快速上手）、[plugin.md](./plugin.md)
> （声明式服务插件）、[todo.md](./todo.md)（待办清单）
> 依赖边界：仅使用 JDK 与 `i2f-jdk` 模块内既有能力，不依赖 `i2f-springboot-ops-starter`，不引入三方依赖。

---

## 1. 定位与设计目标

`HitlAgent` 是一个**无状态引擎 + 运行期依赖上下文 + 单 Session 数据面 + 控制面配置**的通用 ReAct Agent 底座，面向以下场景：

- **前端交互式**：通过事件流实时回显推理、工具、插话、审批等阶段，由上层适配层（如 SSE）翻译事件；
- **后端自动化**：`complete` 一次性阻塞调用，或 `createSession` + `append` 多轮驱动；
- **HITL 人工审批**：工具调用前可暂停等待人工决定，审批回填后恢复执行；
- **结构化输出**：内部自我续跑临时结果工具，最终从会话取值。

设计原则：

1. **统一追加驱动**：所有外部输入经 `append` 进入待投递队列，由单飞驱动者在安全边界消费，不区分同步/异步两套入口。
2. **控制面、数据面、运行期依赖分离**：配置只放在 `HitlAgentContext`；所有会话状态（消息、计数、审批表、队列、结果）统一挂在
   `HitlAgentSession`（单会话数据面）；模型、工具管理器、RAG、技能、序列化器等运行期依赖由 `HitlRuntimeContext` 提供。
3. **可观测**：统一事件对象 `HitlAgentEvent` + 简单 `Consumer` 列表，事件与状态变更严格同步有序。
4. **可持久化**：除运行时接线字段（`runtimeContext` / `running` / `mutex` / `eventConsumers` / `promptInjector` /
   `pendingMessageActionMap` / `cache`）外，会话状态均为 POJO / List / Map，可直接 JSON
   序列化快照；提供 `HitlAgentSessionStore` 接口与默认文件系统实现
   `DefaultHitlAgentSessionStore`。

---

## 2. 四层架构

```
HitlAgent（无状态引擎 / 对外门面）
  ├─ runtimeContext：运行期依赖上下文（默认 DefaultHitlRuntimeContext，Session 级可覆盖）
  │    └─ 依赖：model / toolManager / ragWorker / skillsTools / jsonSerializer / toolPool / embeddingCache
  ├─ 对外 API：createSession / append / appendMessage / resume / resolveApproval / complete / resolveRuntime
  └─ 内部：单飞驱动循环 drive → runGenerateLoop → inferRound + 协作组件编排

HitlRuntimeContext（运行期依赖上下文）
  ├─ DefaultHitlRuntimeContext：字段式默认实现
  ├─ ContextHitlRuntimeContext：基于 IContext 容器按类型解析依赖
  └─ DelegatingHitlRuntimeContext：委托包装器（非空覆盖，否则委托父上下文）

HitlAgentContext（控制面，会话创建时注入）
  └─ 配置、开关、策略、限额阈值、custom

HitlAgentSession（单会话数据面）
  ├─ 会话标识 sessionId / 历史消息 / 历史归档 historyList / 工具快照 / 控制面引用 / runtimeContext / runStatus / errorMessage
  ├─ 运行态：推理与工具计数、lruToolNames、recycleMap、审批表、预执行表、
  │          structureResultTool / structureResult、toolCallCountMap / toolFailureCountMap
  ├─ 待投递队列：pendingMessageList + pendingMessageActionMap
  ├─ 运行控制：running + mutex（transient）、promptInjector（transient，会话级额外系统提示注入器）、activeAction、eventSeq
  ├─ 扩展：extensions、cache（transient）
  └─ 事件接线：eventConsumers（transient）
```

### 2.1 包结构与职责

| 文件                                          | 职责                                                                                                                                                                                                                                                                                                                                                                                           |
|---------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `HitlAgent`                                 | 对外门面、运行期上下文解析 `resolveRuntime`、会话创建、统一追加/恢复/审批/一次性调用、单飞驱动循环 `drive`、ReAct 循环 `runGenerateLoop`、单轮流水线 `inferRound`、待投递队列与安全边界、结构化结果工具构造、运行时容器懒初始化                                                                                                                                                                                                                                             |
| `HitlAgentContext`                          | 控制面配置（开关 / 策略 / 限额 / 阈值 / custom）                                                                                                                                                                                                                                                                                                                                                            |
| `HitlAgentSession`                          | 单 Session 数据面（历史、运行态、队列、事件消费者与单飞锁），提供 `last()` / `structureResult()` / `pendingMessages()` / `historyMessages()` / `historyList()` / `onEvent` / `offEvent` / `fireEvent`；`createSession` 时生成 `sessionId`；`promptInjector`（transient，会话级额外系统提示注入器，`setPromptInjector` / 链式 `promptInjector(...)`）                                                                                            |
| `HitlPromptInjector`                        | 会话级额外系统提示词注入器（`@FunctionalInterface`）：`List<String> inject(HitlAgentSession session)`，每轮推理构建请求时由 `HitlContextInjector` 回调，返回内容前置为 `SystemMessage` 并发射 `echo_system_inject`，不写入会话历史                                                                                                                                                                                                           |
| `service/*`                                 | 声明式 AI 服务代理层：`HitlServices`（接口代理为声明式 AI 服务）、`HitlServiceDynamicProxyHandler`（解析 `i2f.ai.std.service.annotations.*` 注解并装配会话参数）、`HitlServiceEventConsumer`（声明式服务事件消费者）、`HitlServiceException`（声明式服务异常，可获取 session / proxyHandler / toolManager）、`HitlServiceSessionMutator`（会话创建后、驱动前改写会话数据面）、`HitlServiceToolManager`（请求级工具管理：合并 `@AiTools` 本地工具与基座 ToolManager、按 tags 过滤、`@AiSkills` 重定向/隐藏） |
| `HitlRequest`                               | 输入请求（消息列表 + 轮次语义 `action`，含 `Action.summary` 常量）                                                                                                                                                                                                                                                                                                                                             |
| `HitlMessage`                               | 会话消息载体（`user` / `assistant` / `system` / `tool` 标准类型 + `summary` 扩展类型），负责与 `AiMessage` 互转                                                                                                                                                                                                                                                                                                    |
| `HitlStructureResult`                       | 结构化输出结果（`data` / `success` / `message`）                                                                                                                                                                                                                                                                                                                                                      |
| `runtime/HitlRuntimeContext`                | 运行期依赖上下文接口：`model()` / `toolManager()` / `ragWorker()` / `skillsTools()` / `jsonSerializer()` / `toolPool()` / `embeddingCache()`，全部为无参获取方法                                                                                                                                                                                                                                                  |
| `runtime/impl/DefaultHitlRuntimeContext`    | 字段式默认实现：默认 `Json2Serializer`、`HitlAgent.SHARED_TOOL_POOL`，`embeddingCache` 为 null 时回退 `RagEmbeddingCache.sharedEmbeddingCache()`                                                                                                                                                                                                                                                             |
| `runtime/impl/DelegatingHitlRuntimeContext` | 委托包装器：持有父上下文与 7 个可空覆盖字段，字段非空使用本类值，否则委托父上下文；提供链式 `withXxx` 方法                                                                                                                                                                                                                                                                                                                                 |
| `runtime/impl/ContextHitlRuntimeContext`    | 基于 `IContext` 按类型解析依赖：`getBean(类型)` 获取 model / toolManager / ragWorker / skillsTools / IJsonSerializer / RagEmbeddingCache；jsonSerializer 未注册回退 `Json2Serializer`，embeddingCache 未注册回退共享单例，toolPool 默认共享线程池                                                                                                                                                                                  |
| `event/HitlAgentEvent`                      | 统一事件对象（`type` / `data` / `seq` / `timestamp`）                                                                                                                                                                                                                                                                                                                                                |
| `event/HitlAgentEventType`                  | 事件类型常量表（`echo_*` 回显类、`action_*` 控制类，事件值为小写下划线命名）                                                                                                                                                                                                                                                                                                                                             |
| `internal/HitlEventEmitter`                 | 事件构造与发射入口，统一调用 `session.fireEvent`                                                                                                                                                                                                                                                                                                                                                           |
| `internal/HitlToolCallExecutor`             | 工具调用执行：幂等跳过、审批、预执行、结构化临时工具、并行/超时、顺序对齐、单工具限额/熔断、工具事件                                                                                                                                                                                                                                                                                                                                          |
| `internal/HitlContextInjector`              | 外部系统提示词（`session.promptInjector`）、技能推荐与清单、工具过滤/LRU 裁剪、主动 RAG 注入及系统消息事件                                                                                                                                                                                                                                                                                                                       |
| `internal/HitlHistoryCompactor`             | 历史截断/总结压缩、总结结果重组、`ref://` 回收、头部未配对 tool 裁剪、置顶 system 合并                                                                                                                                                                                                                                                                                                                                      |
| `internal/HitlModelInvoker`                 | 单轮模型推理调用：普通 `AiModel` 走 `generate`；`StreamAiModel` 走流式回调并逐分片发射 `echo_assistant_delta` 打字机事件，结束后合并为完整 `AssistantMessage`                                                                                                                                                                                                                                                                      |
| `store/HitlAgentSessionStore`               | 会话持久化存储抽象：`store(HitlAgentSession)` / `load(String sessionId)`（JSON 序列化 / 反序列化）                                                                                                                                                                                                                                                                                                              |
| `store/DefaultHitlAgentSessionStore`        | 默认文件系统会话存储：`StdConst.RUNTIME_PERSIST_DIR/agent-sessions/{sessionId}/data.json`（UTF-8 JSON，sessionId 白名单校验防路径穿越）                                                                                                                                                                                                                                                                              |
| `tool/*`                                    | 审批模型：`HitlToolCallApproval`、`HitlToolPreCalledResult`、策略接口及 `AnyTagAllow…` / `FullAccess…` 实现                                                                                                                                                                                                                                                                                                |
| `tools/*`                                   | 内置工具：`RecycleTools`（`ref://` 回收内容读取）、`DynamicToolLoaderTools`（动态工具发现/加载）、`RagEmbeddingCache`（推荐 embedding 缓存，`sharedEmbeddingCache()` 提供进程级共享单例）                                                                                                                                                                                                                                             |
| `docs/*`                                    | 模块文档：`framework.md`（框架设计）、`plan.md`（需求与设计）、`quickstart.md`（快速上手）、`plugin.md`（声明式服务插件）、`todo.md`（待办清单）                                                                                                                                                                                                                                                                                        |

---

## 3. 对外 API 与会话生命周期

```java
// 设置/替换 Agent 级运行期依赖上下文
public void setRuntimeContext(HitlRuntimeContext runtimeContext)

// 解析会话生效的运行期上下文：Session 指定优先，否则 Agent 自身（为 null 时同步双检懒创建默认实现）
public HitlRuntimeContext resolveRuntime(HitlAgentSession session)

// 创建 Session（只初始化数据面，不触发推理）
public HitlAgentSession createSession(HitlRequest request, HitlAgentContext ctx)

// 统一追加入口：消息入待投递队列；空闲则当前线程取得单飞锁同步驱动，运行中只入队立即返回
public HitlAgentSession append(HitlAgentSession session, HitlRequest append)

// 单条便捷追加
public HitlAgentSession appendMessage(HitlAgentSession session, HitlMessage message)

// 恢复驱动，等价于 append(session, null)
public HitlAgentSession resume(HitlAgentSession session)

// 审批回填后自动 resume
public HitlAgentSession resolveApproval(HitlAgentSession session, List<HitlToolCallApproval> approvals)

// 一次性阻塞调用：createSession + append；无有效消息时只初始化会话
public HitlAgentSession complete(HitlRequest request, HitlAgentContext ctx)
```

运行期上下文解析规则：

- `HitlAgent.runtimeContext` 默认为 `new DefaultHitlRuntimeContext()`，可通过 `setRuntimeContext` 替换为容器解析实现（如
  `ContextHitlRuntimeContext`）或自定义实现。
- `HitlAgentSession.runtimeContext` 为 transient 的会话级覆盖；为空时使用 Agent 自身上下文；非空时优先使用 Session
  的上下文（通常为 `new DelegatingHitlRuntimeContext(agent.getRuntimeContext())` 并覆盖请求级能力的委托实现）。
- `resolveRuntime(session)` 统一执行上述解析；Agent 自身上下文为 null 时同步双检懒创建 `DefaultHitlRuntimeContext`。

### 3.1 驱动模型：统一追加 + 单飞

会话锁 = `session.mutex()` 监视器 + `session.running` 标志：

```
append(session, req):
  normalize(req) → incoming（过滤 null），记录 action
  synchronized(mutex):
    ensureRuntime(session)
    incoming 非空：pendingMessageList.addAll(incoming)
                    action 非空：按消息实例写入 pendingMessageActionMap
    if running: return session                      // 运行中：只入队，由运行驱动者消费
    ctx.interrupt = false                           // 每次空闲态驱动接口调用前重置中断开关
    if !incoming.isEmpty() && runStatus in {approval, summary_done}:
      return session                                // 暂停态：只入队，等待 resolveApproval/resume
    running = true                                  // 当前线程成为驱动者
  return drive(session)                             // 当前线程同步驱动

drive(session):
  try:
    updateRunStatus(running)
    while (true):
      runGenerateLoop(session)
      synchronized(mutex):
        暂停态（approval / summary_done）：保留 activeAction，running=false，返回
        终止态（limited / interrupted / error）：清空 activeAction，running=false，返回
        finish：清空 activeAction；队列非空则继续循环，否则 running=false 返回
  catch (Throwable e):
    synchronized(mutex): errorMessage / activeAction=null / runStatus=error / running=false
    emit echo_error、action_run_status(error)
  finally:
    synchronized(mutex): running = false
```

关键语义：

- **单飞**：同一 Session 任意时刻只有一个驱动循环；入队与 `running` 判定、退出前复查队列都在同一把锁内，避免丢失唤醒。
- **同步阻塞边界**：空闲时 `append` 的调用线程会一直执行到下一暂停点或 `finish`；运行中其他线程调用 `append` 只入队并立即返回。
- **暂停态不自动续跑**：`approval`、`summary_done` 期间带消息的 `append` 只入队；必须由 `resolveApproval` 或 `resume`
  （空追加）显式恢复。
- 其余状态（`finish` / `limited` / `interrupted` / `error`）再次 `append` 即开启新驱动序列。
- **中断开关重置**：控制面 `HitlAgentContext.interrupt`（`volatile`）在 `createSession` 与每次空闲态驱动接口调用前（`append`
  覆盖 `appendMessage` / `resume` / `resolveApproval`，`complete` / `completeAutoContinue` 经 `createSession + append`
  ）重置为 `false`；运行中插话 `append` 不重置，避免清除并发中断信号。

### 3.2 ReAct 循环（`runGenerateLoop`）

每一轮按顺序检查：

1. 当前线程被中断或控制面 `ctx.interrupt=true` → 发 `action_run_status(interrupted)` 后退出；
2. 推理次数达到 `maxInferCount` 或工具调用次数达到 `maxToolCallCount` → `limited` 退出；
3. 递增推理次数，执行单轮流水线 `inferRound(session)`；
4. 再次检查中断（线程中断或控制面开关）→ `interrupted` 退出；
5. 再次检查工具调用次数上限 → `limited`；
6. 无历史消息 → `finish`；
7. `resolvedSummaryResult(session)` 命中 → 发射 `action_summary_done`；默认（`enableAutoContinueSummary=false`）置
   `summary_done` 并发射 `action_run_status` 后退出（等待外部 `resume`）；开启时保持 `running` 直接 `continue`
   以重组后的历史继续下一轮，中断、审批与限额检查仍在后续轮次生效；
8. `truncateOrCompressMessageList(session)` 命中 → 内部 `continue`（不对外暴露瞬时状态）；
9. 末条消息为带 `tool_calls` 的 assistant → `onToolCallsApproval` 判定：需要审批则预置审批表，置 `approval`
   ，发射 `action_approval_required` + `action_run_status` 后退出；
10. 若本轮发生过压缩/截断且无需审批 → `continue`；
11. 末条为无 `tool_calls` 的 assistant：
    - `handleStructureResult` 命中 → 注入结果存储指令/临时工具，内部 `continue`；
    - 否则置 `finish` 退出。

---

## 4. 待投递队列与安全边界

所有外部输入统一进入 `session.pendingMessageList`（FIFO），仅在安全边界投递：

- **安全边界判定 `isInterjectSafeBoundary`**：取历史最后一条标准类型消息（跳过 `summary` 等非标准消息）；若为带 `tool_calls`
  的 assistant 则不投递（保证 `assistant(tool_calls)` 后紧跟同序 `tool` 消息）；其余情况安全。
- **总结轮独占 `isSummaryExclusive`**：`activeAction == summary` 或历史中存在 `summary` 类型消息时不投递。
- **投递过程 `drainPendingMessages`**：在锁内一次性取出队列全部消息并清空；逐条处理：**先发射 `echo_interject`**
  （先回显），再写入 `session.messageList` 与当前目标消息列表（`modelReq.getMessageList()`，为 null 时仅写历史，且跳过
  `toAiMessage()` 为 null 的项）；若该消息关联了 action，则写入 `session.activeAction`。

消费时机（每轮 `inferRound` 内两处）：

1. **轮首**：在消息转换、技能/工具/RAG 推荐之前消费，保证追加内容能参与本轮推荐与上下文构建；
2. **工具执行之后**：在 `recycleToolMessage` 之后、`mergeTopSystemMessage` 与模型调用之前消费（此时 assistant/tool
   已成对完整）。

---

## 5. 单轮流水线 `inferRound`

顺序如下（★ 为事件发射点）：

0. 通过 `agent.resolveRuntime(session)` 获取本轮生效的运行期依赖上下文；
1. `ensureRuntime(session)`，初始化 `modelReq`（消息与工具列表为 `CopyOnWriteArrayList`）；
2. 预填 `ToolCallContextHolder`：`request` / `ctx` / `modelReq` / `session`；
3. ★ `echo_progress("准备上下文...")` → 轮首安全边界投递队列（★ `echo_interject`）；
4. `HitlMessage → AiMessage` 转换（跳过 null 及 `toAiMessage()` 为 null 的项）；
5. 上下文注入 `HitlContextInjector.inject`（均用 `add(0, ...)` 前置，执行顺序为 `injectPrompt → injectPositiveRag →
   injectSkills → injectTools`，先执行的排在更靠近对话消息的末尾以命中 KV Cache）：
    - 外部系统提示词（`injectPrompt`：`session.promptInjector` 为 null 时跳过，回调返回 `List<String>`，忽略 null/空白项，
      逆序遍历插入保证返回列表顺序与最终 system 顺序一致，★ `echo_system_inject`）；
    - 主动 RAG（`injectPositiveRag`：最后一条标准消息为 user 时检索，前置 `SystemMessage` 注入，★ `echo_system_inject`）；
    - 技能推荐与技能清单（`injectSkills`：★ `echo_system_inject`、`echo_skill`）；
    - 工具收集（`toolManager.listTools()`）、LRU 过滤、暴露工具逐个发射（★ `definition_tool`）、动态工具提示（★
      `echo_dynamic_tool`）、暴露工具名（★ `echo_lru_tools`）；
6. 工具调用执行 `HitlToolCallExecutor.execute`（开头 ★ `echo_progress("工具调用中...")`，`ToolManager.callTool`
   可经控制面拦截器拦截，结果回填 ★ `echo_tool`、`tool`）；
7. 历史回收 `HitlHistoryCompactor.recycleToolMessage`（★ `echo_recycle_map`）；
8. 工具执行后安全边界投递队列（★ `echo_interject`）；
9. `mergeTopSystemMessage` 合并置顶 system（`<system_scope>` 包裹）；
10. 记录 `session.toolList` 快照（不含结构化临时工具），若存在 `structureResultTool` 则追加到 `modelReq.toolList`；
11. `ctx.enableEchoRequestPayload` 时发射 ★ `echo_request_payload`；
12. ★ `echo_progress("模型推理中...")` → `HitlModelInvoker.invoke`：
    - `model` 实现 `StreamAiModel` 时走 `stream(modelReq, consumer)`，每个携带增量内容（text / thinking /
      toolCallRequestList 至少一项非空）的分片发射 ★ `echo_assistant_delta`（data = `AssistantMessageChunk`，仅含
      finishReason / usage 的空分片不发射），结束后用 `StreamChunkMergeHelper.merge` + `fromChunk`
      合并为完整 `AssistantMessage`；
    - 普通 `AiModel` 走 `model.generate(modelReq)`，不发射 `echo_assistant_delta`；
13. assistant 消息写入 `modelReq` 与 `session.messageList`（★ `assistant`），携带 `tool_calls` 时逐个发射 ★ `request_tool`；
14. ★ `echo_progress("推理完成")`；
15. 单轮重置：`clear()` 清空 `toolCallApprovalList` / `toolPreCalledResultList`
    （保留容器、计数、`recycleMap`、`lruToolNames`、`structureResult` 等）。

说明：注入到 `modelReq` 的临时系统消息（外部系统提示词、主动 RAG、技能推荐、技能清单、动态工具提示）**不写入
** `session.messageList`。

---

## 6. 上下文注入规则

- **外部系统提示词**：`session.promptInjector` 非空时每轮推理回调 `inject(session)`，返回 `List<String>` 非空则逐条以
  `SystemMessage` 前置注入（逆序插入保证返回顺序与最终 system 顺序一致，忽略 null/空白项），发射 `echo_system_inject`；
  `injectPrompt` 最先执行，因而位于注入区末尾、最靠近对话消息，适合随会话/请求动态变化的补充内容。
- **技能**：需 `enableSkills && enableTools && runtime.skillsTools() != null`。推荐需 `enableSkillRecommend`
  且 `runtime.ragWorker().getModel() != null` 且存在用户文本；推荐内容以 `SystemMessage` `add(0, ...)`
  注入并发射 `echo_system_inject`；技能清单非空时同样前置注入并发射 `echo_skill`。
- **工具**：需 `enableTools`。收集 `runtime.toolManager().listTools()` 后走 `filterTools`：
    - `enableLruTools=false` 时直接全量暴露；
    - 开启时：先取 `maxLruToolsCount` 的约 25%（至少 3 个）高频 LRU 工具（`lruToolNames`
      头部），再追加语义推荐工具（需 `enableLruToolRecommend` 且 embedding 模型可用），最后补剩余 LRU 工具，`LinkedHashSet`
      去重后单遍截断到 `maxLruToolsCount`；
    - 框架固定工具按名称后缀识别并始终保留：动态加载工具（开启 LRU 时）、技能工具（开启技能时）、RAG 工具（开启 RAG
      时）、回收工具（开启回收结果或参数时）。
- **主动 RAG**：需 `enableRags && enablePositiveRag && runtime.ragWorker() != null`，且最后一条标准消息为 user
  且文本非空；检索结果以 `SystemMessage` 前置注入并发射 `echo_system_inject`。

---

## 7. 工具调用执行（`HitlToolCallExecutor`）

执行对象是**历史末条 assistant(tool_calls)** 中记录的调用（从 `modelReq` 消息尾部向前扫描：连续 tool 消息收集为已执行
id，命中 assistant 停止）：

1. **动态加载容器**：设置 `DynamicToolLoaderTools` 的 loadedTools 列表；
2. **预处理 `prepareCalls`**：
    - 更新 `lruToolNames`（结构化临时工具调用不参与 LRU）；
    - 递增 `currentToolCallCount`，达到 `maxToolCallCount` 时向审批表追加拒绝项（限流保护）；
3. **逐调用执行**（`enableParallelToolCalls=true` 提交 `runtime.toolPool()`
   ，否则当前线程串行；每次任务通过 `ToolCallContextHolder.copyOf()` 获得上下文副本）：
    - 已存在同 id 的 tool 结果 → 幂等跳过；
    - 非结构化调用先做**单工具限额校验**：同参数失败次数达到 `maxSingleToolSameArgumentFailureCount`
      直接返回熔断占位；当 `maxSingleToolCallCount > 0` 时递增 `toolCallCountMap[name]`，超过上限返回限额占位（两项 `<=0`
      均不限制）；
    - **审批判定**：审批表中同 id 项 `reject=true` → 返回拒绝占位文本（不计入失败熔断）；
    - **外部预执行结果**：`toolPreCalledResultList` 同 id 命中直接采用内容；
    - **结构化临时工具**：调用名匹配 `structureResultTool` 时通过 `ToolRawHelper` 直接执行；
   - 其余走 `toolManager.support` / `callTool`，结果非 `CharSequence` 时通过 `runtime.jsonSerializer()` 序列化；
   - **控制面拦截器**：`ctx.toolCallInterceptor` 非空时，`ToolManager.callTool`
     调用点改为 `interceptor.callTool(request, manager)`，由拦截器决定委托 `manager.callTool(request)` 或短路返回；本地工具与
     MCP 工具统一生效；
    - 执行异常（非审批拒绝、非结构化调用）累加 `toolFailureCountMap["name##arguments"]`
      并返回错误文本占位；任务内部兜底异常也会生成占位 `ToolMessage`，避免被误判为超时；
4. **等待与超时**：按 `toolCallMaxWaitTimeoutSeconds` 等待 `CountDownLatch`
   ，未回填结果的调用统一生成 `"[warn] tool execute timeout!"` 占位；
5. **动态工具回填**：本次执行期间加载的新工具加入 `lruToolNames` 头部；
6. **结果回填 `appendToolMessages`**：
    - 对齐模式（`enableAlignToolCallResultOrder` 默认 `true`）：先移除之前预置的同 id tool 消息，再按 `tool_calls`
      请求顺序回填全部结果；
    - 非对齐模式：直接追加本轮新产生的结果；
    - 新回填结果按最终写入顺序发射 `echo_tool` 与 `tool`（预置已执行项不重复发射）；
    - 任何拒绝/超时/异常/限额占位都生成 `ToolMessage`，保证 `assistant(tool_calls)` 与 tool 消息始终成对。

---

## 8. 历史压缩与回收（`HitlHistoryCompactor`）

- **截断/总结压缩 `truncateOrCompressMessageList`**：从尾部向前收集标准消息，达到 `maxHistoryCount`
  时触发；先 `trimHeadUnpairedToolCalls` 移除头部连续的未配对 tool 标准消息（遇到非标准或非 tool 消息即停止，避免误删）。
    - 总结模式（`enableSummaryHistory=true`）：`compressBySummary`
      腾出位置、清空最后一条有效标准助手消息的工具调用列表并追加 `summary` 消息；后续由 `resolvedSummaryResult`
      在模型产出总结助手消息后重组历史（保留首条 system、首条 user、末条 user，追加 `summary all.`、总结 assistant
      消息与 `continue`），并默认触发 `summary_done` 暂停；`enableAutoContinueSummary=true` 时保持 `running` 自动继续。
    - 截断模式：`truncateHistory` 保留首条 system、首条 user、末条 user（按原顺序插回头部）。
- **历史归档 `historyList`**：受控制面 `enableKeepHistoryList`（默认 `true`
  ）控制；开启时，历史截断/总结压缩替换 `session.messageList`
  时，将其丢弃、不再保留的消息按对象身份判定后深拷贝追加到 `session.historyList`（`AiMessage.copy()`
  由各消息实现类各自深拷贝、`ToolCallRequest.copy()` 拷贝工具调用，`HitlMessage.copy()`
  委托内部 `AiMessage`，`rawMessage/rawRequest` transient 不复制），保证 `historyList + messageList`
  为完整会话历史且尽量不重复；`resolvedSummaryResult` 重组时同样只归档丢弃消息。关闭时不再归档被丢弃消息，
  `ensureRuntime` 会释放已有 `historyList` 并保持为 `null`，适用于自动化场景节省内存。
- **引用回收 `recycleToolMessage`**：开启 `enableRecycleToolMessage` / `enableRecycleToolArgument` 时，对超出保留条数且长度超过阈值的
  tool 结果与工具参数执行 `RecycleTools.recycleArguments`，生成 `ref://xxx` 占位并写入 `session.recycleMap`；
  同时经 `RecycleTools.setRecycleMap(recycleMap)` 将同一映射写入 `ToolCallContextHolder`
  （键为 `RecycleTools.CONTEXT_KEY_RECYCLE_MAP`），回收工具 `ref_content` 通过 `RecycleTools.getRecycleMap()` 读取还原内容，
  工具线程上下文由 `ToolCallContextHolder.copyOf()` 传播。回收后映射非空或发生变化时发射 `echo_recycle_map`。
- **置顶 system 合并 `mergeTopSystemMessage`**：`enableMergeTopSystemMessage=true` 时把 `modelReq` 中所有 `SystemMessage`
  用 `<system_scope>...</system_scope>` 包裹后合并为单条置于列表头部。

---

## 9. 事件系统

- **事件对象**：`HitlAgentEvent{type, data, seq, timestamp}`。
- **分发方式**：会话持有 `eventConsumers`（懒创建 `CopyOnWriteArrayList`），通过 `onEvent` / `offEvent` 增删；
  `HitlEventEmitter.emit` 构造事件并填充 `timestamp`，`fireEvent` 在 `synchronized(this)` 内递增 `eventSeq`（从 1 开始），
  `timestamp <= 0` 时再兜底填充，随后**同步、同线程、按注册顺序**
  依次调用消费者；单个消费者抛出的异常被捕获隔离，不影响其他消费者与推理流程。
- **发射顺序**
  ：与状态和消息写入顺序严格一致。工具并行执行期间不在工作线程发射事件，统一在结果回填阶段按最终消息写入顺序发射 `echo_tool` / `tool`。
- **事件清单**（完整 data 载荷说明见 `HitlAgentEventType` 与 [plan.md](./plan.md) §4.3）：

| 类别    | 事件                                                                                                                                                                                                           |
|-------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 阶段与回显 | `echo_progress`、`echo_interject`、`echo_system_inject`、`echo_skill`、`echo_dynamic_tool`、`echo_lru_tools`、`echo_recycle_map`、`echo_request_payload`、`echo_assistant_delta`、`echo_error`、`echo_usage`（预留，基座不发射） |
| 消息与工具 | `definition_tool`、`request_tool`、`assistant`、`echo_tool`、`tool`                                                                                                                                              |
| 状态控制  | `action_run_status`、`action_approval_required`、`action_summary_done`                                                                                                                                         |

- 事件不写入历史、不进入快照字段；上层适配层可基于这些事件翻译为 SSE 等前端协议。
- **打字机分步消费**：`echo_assistant_delta` 仅携带增量内容，上层可用 `step` / `currStep` 状态机区分思考与正文
  （初始均 `start`，分片含 `thinking` → `currStep=think`，含 `text` → `currStep=content`；`currStep != step` 时输出
  `============` 换行 `currStep ...` 分割行并推进 `step`）。模型通常先输出 think 再输出正文，可按分割行区分思考内容与正文内容；独立测试工程
  `StreamStepPrinter` 即按此消费。

---

## 10. 运行状态与恢复契约

`HitlAgentSession.RunStatus`：

| 状态             | 含义             | 外部动作与恢复方式                                                                             |
|----------------|----------------|---------------------------------------------------------------------------------------|
| `running`      | 驱动运行中          | 无需动作（`append` 只入队）                                                                    |
| `finish`       | 本轮正常结束         | 通过 `append` 传入新输入开启下一轮                                                                |
| `approval`     | 等待工具审批         | `resolveApproval(session, approvals)` 或直接设置 `session.toolCallApprovalList` 后 `resume` |
| `summary_done` | 会话总结完成、历史已重组   | 归档/输出总结后 `resume(session)` 继续（仅 `enableAutoContinueSummary=false`；开启时自动继续不暂停）         |
| `limited`      | 达到推理或工具调用次数上限  | 新输入重新 `append`                                                                        |
| `interrupted`  | 线程中断或控制面中断开关退出 | 新输入重新 `append`（调用前自动重置开关）                                                             |
| `error`        | 驱动/推理异常        | 读取 `errorMessage`，新输入重新 `append`                                                      |

- **审批暂停**：`onToolCallsApproval` 依据策略（默认 `AnyTagAllowHitlToolCallApprovalStrategy(auto)`
  ；未配置时使用）为本轮所有调用预置审批表：需审批项 `reject=true`，无需审批项 `reject=false`；会话在 `approval`
  暂停并发射 `action_approval_required`（`toolCalls` + `approvals`）。外部只需回填拒绝项；`resolveApproval`
  仅复制 `id / reject / rejectReason`，空列表/`null` 视为全部批准。
- **结构化输出**：`enableStructureResult=true` 且 `structureResultType` 非空时，无工具调用的 assistant
  会被注入 `please call tool "...result_store_<uuid>"...`
  指令与临时结果工具并内部续跑；模型调用该工具后写入 `session.structureResult`，最终从 `session.structureResult()`
  获取 `data / success / message`。
- **异常**：驱动外层捕获 `Throwable`，写入 `errorMessage`（异常类 + 消息），置 `error`，发射 `echo_error`
  与 `action_run_status(error)`；状态迁移与 `running` 复位在同一锁内完成，避免错误窗口的丢失唤醒。
- **控制面中断**：`HitlAgentContext.interrupt` 为 `volatile` 开关，外部线程置为 `true`
  后，驱动在下一次检查点（循环顶部或 `inferRound` 之后）以 `interrupted` 退出并发射 `action_run_status(interrupted)`
  ；每次驱动接口调用前自动重置为 `false`。
- **单轮清理**：每轮 `inferRound` 末尾 `clear()`
  清空审批表与预执行表，保留计数、`recycleMap`、`lruToolNames`、`structureResult`。

---

## 11. 运行期上下文与组件扩展

### 11.1 `HitlRuntimeContext`

全部为无参获取方法：

| 方法                 | 返回类型                | 说明                                                                                                                             |
|--------------------|---------------------|--------------------------------------------------------------------------------------------------------------------------------|
| `model()`          | `AiModel`           | 必需，执行 `generate(AiRequest)` 返回 `AssistantMessage`；实现 `StreamAiModel` 时走流式并发射 `echo_assistant_delta`；返回 null 会触发异常进入 `error` 状态 |
| `toolManager()`    | `ToolManager`       | 工具清单与执行；支持 `AbstractMcpToolGatewayManager` 或自定义实现（如 `ContextAppToolManager`）                                                   |
| `ragWorker()`      | `RagWorker`         | 推荐与主动 RAG 的 embedding 能力；未配置时技能/工具推荐自动跳过，不抛异常                                                                                  |
| `skillsTools()`    | `SkillsTools`       | 技能清单提供者；未配置时跳过技能注入                                                                                                             |
| `jsonSerializer()` | `IJsonSerializer`   | 用于工具参数/结果与结构化结果的序列化                                                                                                            |
| `toolPool()`       | `ExecutorService`   | 工具并行执行线程池                                                                                                                      |
| `embeddingCache()` | `RagEmbeddingCache` | 语义推荐 embedding 缓存                                                                                                              |

解析优先级：`session.getRuntimeContext()` 非空时使用 Session 的，否则使用 `agent.getRuntimeContext()`；后者为 null 时懒创建
`DefaultHitlRuntimeContext`。

### 11.2 实现类

| 实现类                            | 解析与默认值行为                                                                                                                                                                                                                                                                                                               |
|--------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `DefaultHitlRuntimeContext`    | 字段式持有 7 项依赖；`jsonSerializer` 默认 `new Json2Serializer()`；`toolPool` 默认 `HitlAgent.SHARED_TOOL_POOL`；`embeddingCache` 为 null 时 `embeddingCache()` 回退 `RagEmbeddingCache.sharedEmbeddingCache()`                                                                                                                          |
| `ContextHitlRuntimeContext`    | 持有 `IContext`（默认 `new ListableNamingContext()`）与 `toolPool`（默认 `SHARED_TOOL_POOL`）；model / toolManager / ragWorker / skillsTools / IJsonSerializer / RagEmbeddingCache 均通过 `context.getBean(类型)` 解析；jsonSerializer 未注册时回退固定实例 `new Json2Serializer()`；embeddingCache 未注册时回退 `RagEmbeddingCache.sharedEmbeddingCache()` |
| `DelegatingHitlRuntimeContext` | 构造要求非空 parent；7 个可空覆盖字段，字段非空时返回本类值，否则委托 parent；`withModel` / `withToolManager` / `withRagWorker` / `withSkillsTools` / `withJsonSerializer` / `withToolPool` / `withEmbeddingCache` 返回自身支持链式调用                                                                                                                         |

共享资源：

- `HitlAgent.SHARED_TOOL_POOL`：进程级共享工具线程池（core = CPU*2+2、max = CPU*4+2、队列 512、`CallerRunsPolicy`），非 daemon
  线程。
- `RagEmbeddingCache.sharedEmbeddingCache()`：进程级共享单例（`type = "dynamic-recommend"`，缓存文件
  `StdConst.RUNTIME_TMP_DIR/embedding-cache/dynamic-recommend.json`），懒创建时执行 `load()` 加载本地缓存并启动后台 daemon
  刷盘线程（每 30 秒全量落盘）。

### 11.3 Spring Boot 自动配置

`i2f-springboot-ai-starter` 的 `AiAgentAutoConfiguration` 在 `i2f.springboot.ai.agent.enable`（默认 true）开启时提供：

- `HitlRuntimeContext` Bean：`i2f.springboot.ai.agent.runtime-context.enable`（默认 true）且容器中无其他实现时，注册
  `new ContextHitlRuntimeContext(new SpringContext(applicationContext))`；
- `HitlAgent` Bean：`i2f.springboot.ai.agent.hitl.enable`（默认 true）且容器中无其他实例时，创建 `HitlAgent` 并挂载可选的
  `HitlRuntimeContext` Bean（缺省则新建 `ContextHitlRuntimeContext`）。

### 11.4 其他扩展点

| 扩展点                                         | 说明                                                                                                                                                                      |
|---------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `HitlAgentContext.toolCallApprovalStrategy` | 自定义审批策略，实现 `needApproval(call, def, ctx)`；`def == null` 或工具无 tag 时默认策略 fail-closed 需审批                                                                                  |
| `HitlAgentContext.toolCallInterceptor`      | 自定义工具调用拦截器（`HitlToolCallInterceptor`）：直接拦截 `ToolManager.callTool`，统一覆盖本地工具与 MCP 工具；为 null 时直接调用 manager，可委托 `manager.callTool` 或短路返回结果                                  |
| `HitlAgentSession.promptInjector`           | 会话级额外系统提示词注入器（`HitlPromptInjector`）：每轮构建模型请求时回调 `inject(session)` 返回 `List<String>`，前置注入为 `SystemMessage` 并发射 `echo_system_inject`，不写入会话历史，位于内置技能/工具/RAG 提示词之后（更靠近对话消息） |
| 内置工具                                        | `RecycleTools`、`DynamicToolLoaderTools` 需由使用方注册进 `ToolManager`，基座不主动装载                                                                                                  |

工具执行线程可通过 `ToolCallContextHolder` 获取当前上下文：`HitlAgent.HOLDER_KEY_REQUEST`（请求视图）、`HOLDER_KEY_CTX`
（控制面）、`HOLDER_KEY_MODEL_REQ`（模型请求）、`HOLDER_KEY_SESSION`（会话数据面，例如读取会话运行态或写入自定义运行态；
回收映射请使用 `RecycleTools.getRecycleMap()` / `RecycleTools.setRecycleMap(...)`）。

---

## 12. 持久化与外置状态

- **会话标识**：`createSession` 创建 Session
  时生成 `sessionId`（`UUID.randomUUID().toString().replace("-", "").toLowerCase()`，32
  位小写无连字符），作为持久化存储的索引键；手工构造或快照中缺失时由默认存储在 `store` / `load` 时补齐。
- **存储契约**：`i2f.ai.std.agent.hitl.store.HitlAgentSessionStore`
    - `void store(HitlAgentSession session)`：将 `HitlAgentSession` 整体 JSON 序列化保存；
  - `HitlAgentSession load(String sessionId)`：按会话标识 JSON 反序列化恢复，文件不存在、文件为空或反序列化结果为 null
    时返回 `null`。
- **默认实现**：`i2f.ai.std.agent.hitl.store.DefaultHitlAgentSessionStore`
    - 默认根目录：`StdConst.RUNTIME_PERSIST_DIR + "/agent-sessions"`；会话文件：`{根目录}/{sessionId}/data.json`（UTF-8
      JSON，覆盖写入，写前创建目录）；
    - 支持自定义根目录（`new DefaultHitlAgentSessionStore(File baseDir)`）与自定义 `IJsonSerializer`；
  - `store` / `load` 均执行 `sessionId` 白名单校验 `[A-Za-z0-9_-]+`（空或非法值抛 `IllegalArgumentException`），防止路径穿越；
    IO / 反序列化异常包装为 `IllegalStateException`（含 `sessionId` 与文件路径）。
- **恢复使用**：`HitlAgentSession restored = store.load(sessionId);`
  后可直接调用 `agent.append` / `resume` / `resolveApproval`：
    - `ensureRuntime` 会补齐 `CopyOnWriteArrayList`（`messageList` / `toolList` / `pendingMessageList`；
      `enableKeepHistoryList=true` 时也补齐 `historyList`，关闭时释放为 `null`）、
      `ConcurrentHashMap`（`recycleMap`，过滤 null
      key/value、计数表）并懒创建 `mutex` / `eventConsumers` / `pendingMessageActionMap`；
    - 事件消费者需要外部重新 `onEvent` 注册。
- **不随快照恢复的内容**：
    - transient 运行时接线：`runtimeContext`、`pendingMessageActionMap`（未投递消息与 action 的关联）、`running`、`mutex`、
      `eventConsumers`、`promptInjector`、`cache`；
    - `ToolRawDefinition` 的 transient 绑定：`bindMethod` / `bindClass` / `bindTarget`
      （结构化临时工具在需要时按 `structureResultType` 自动重建）；
  - 控制面接口 / Class 类型字段（`toolCallApprovalStrategy`、`toolCallInterceptor`、`structureResultType`、`custom` 等）无法由
      JSON 多态还原，恢复后如需使用应由使用方重新注入配置；`toolList` 为接口列表快照，恢复后可为空，下一轮推理会重新填充。
- **自定义存储**：使用方按自己的存储方案（数据库 / Redis / 对象存储等）实现 `HitlAgentSessionStore`
  即可接入持久化与恢复；快照字段为 `HitlAgentSession` 全部非 transient 字段。

---

## 13. 核心不变式

1. `assistant(tool_calls)` 后必须紧跟同序 tool 消息；`enableAlignToolCallResultOrder` 默认 `true`。
2. 插话只在安全边界插入；总结独占轮（存在 `summary` 消息或 `activeAction=summary`）不投递插话。
3. 待投递消息先发射 `echo_interject`，再写入历史。
4. 同一 Session 任意时刻只有一个驱动循环（`running` + `mutex` 单飞）。
5. 暂停态（`approval` / `summary_done`）下带消息的 `append` 只入队，不自动续跑。
6. 审批表 / 预执行表只活一轮；审批暂停出口预置全量条目。
7. 系统消息注入使用 `add(0, ...)`，稳定内容靠前以命中 KV Cache；外部提示词等动态内容最先执行、位于注入区末尾（最靠近对话消息）。
8. 历史末尾已执行的 `tool_call_id` 幂等跳过，不重复执行。
9. 任何工具异常 / 超时 / 限额 / 拒绝都生成 `ToolMessage` 占位，不破坏 assistant/tool 配对。
10. 运行期依赖统一经 `resolveRuntime(session)` 获取：Session 级上下文优先于 Agent 级上下文。
11. 控制面中断开关为 `volatile`，外部置 `true` 触发 `interrupted` 退出并发射 `action_run_status(interrupted)`
    ；每次接口调用前自动重置为 `false`。
12. 工具调用统一经 `ToolManager.callTool`；设置 `ctx.toolCallInterceptor` 时由拦截器包裹该调用，异常生成错误占位并计入同参数失败熔断。
