# HitlAgent 通用 Agent 底座 —— 需求与设计

> 所在模块：`i2f-jdk/i2f-ai-std`，包路径：`i2f.ai.std.agent.hitl`。
> 关联文档：[framework.md](./framework.md)（框架设计）、[quickstart.md](./quickstart.md)（快速上手）、
> [plugin.md](./plugin.md)（声明式服务插件）、[todo.md](./todo.md)（待办清单）。
>
> 定位：
> - `HitlAgentContext` = 控制面（配置 / 开关 / 策略 / 限额阈值）；
> - `HitlAgentSession` = 单 Session 数据面（历史、运行态、队列、事件消费）；
> - `HitlAgent` = 无状态引擎（对外门面 + 驱动循环）；
> - `HitlRuntimeContext` = 运行期依赖上下文（模型、工具管理器、RAG、技能、JSON 序列化、工具线程池、embedding 缓存）。
>
> 依赖边界：`i2f-jdk/*` 仅依赖 JDK 与 jdk 模块内既有模块，不引入三方依赖；`hitl` 包仅使用 `java.*` / `javax.*` / `i2f.*` /
`lombok.*`，不依赖 `i2f-springboot-ops-starter`。

---

## 1. 目标与范围

`HitlAgent` 是通用 ReAct Agent 底座，覆盖以下场景：

- **前端交互式**：统一事件对象驱动回显，上层适配层（如 SSE）翻译为前端协议；
- **后端自动化**：`complete` 一次性阻塞调用，或 `createSession` + `append` 多轮驱动；
- **HITL 人工审批**：工具调用前暂停等待外部决定，审批回填后恢复执行；
- **结构化输出**：内部自我续跑临时结果工具，最终从会话取值；
- **流式输出**：模型实现 `StreamAiModel` 时逐分片发射 `echo_assistant_delta`，支持打字机效果。

能力范围：

- 统一追加驱动：所有输入经 `append` 进入待投递队列，由单飞驱动者在安全边界消费；
- 上下文注入：外部系统提示词（`HitlPromptInjector`）、技能推荐与技能清单、工具合并与 LRU 裁剪、基于 embedding 的语义推荐、主动
  RAG；
-
工具执行：并行/串行、超时占位、审批、外部预执行结果、结构化临时工具、顺序对齐、单工具调用次数上限与同参数失败熔断、控制面工具调用拦截器（拦截 `ToolManager.callTool`
，统一覆盖本地与 MCP 工具）；

- 历史治理：截断/总结压缩、历史归档 `historyList`、`ref://` 回收映射、置顶 system 合并；
- 持久化：`HitlAgentSessionStore` 抽象与默认文件系统实现 `DefaultHitlAgentSessionStore`；
- 运行期依赖抽象：`HitlRuntimeContext` 及默认实现、容器解析实现、委托包装实现；
- 运行控制：控制面中断开关（`volatile`，接口调用前自动重置）与线程中断统一以 `interrupted` 退出并发射状态事件。

不在基座范围：多模态输入、工具多模态/特殊返回类型扩展、工具异步任务、标签过滤链（MCP 工具统一走
`ToolManager` 抽象）。

---

## 2. 架构总览

### 2.1 四层模型

```
HitlAgent（无状态引擎 / 对外门面）
  ├─ runtimeContext：运行期依赖上下文（默认 DefaultHitlRuntimeContext，Session 级可覆盖）
  ├─ 对外 API：createSession / append / appendMessage / resume / resolveApproval / complete / resolveRuntime
  └─ 内部：单飞驱动循环 + 协作组件（工具执行 / 上下文注入 / 历史压缩 / 模型调用 / 事件发射）

HitlRuntimeContext（运行期依赖上下文）
  ├─ DefaultHitlRuntimeContext：字段式默认实现
  ├─ ContextHitlRuntimeContext：基于 IContext 按类型解析
  └─ DelegatingHitlRuntimeContext：委托包装器（非空覆盖，否则委托父上下文）

HitlAgentContext（控制面，会话创建时注入）
  └─ 只放配置、开关、策略、限额阈值、custom

HitlAgentSession（单会话数据面）
  ├─ sessionId / 历史消息 / 历史归档 historyList / 工具快照 / 控制面引用 / runtimeContext / runStatus / errorMessage
  ├─ 运行态：计数、lruToolNames、recycleMap、审批表、预执行表、structureResult、单工具计数
  ├─ 待投递队列 pendingMessageList（统一追加/插话）
  ├─ 运行控制：running 标记 + 监视器锁（transient）、promptInjector（transient，会话级额外系统提示注入器）、activeAction、eventSeq
  ├─ 扩展：extensions、cache（transient）
  └─ 事件消费者：List<Consumer<HitlAgentEvent>>（transient，运行时接线）

event/
  ├─ HitlAgentEvent       统一事件对象
  └─ HitlAgentEventType   事件类型常量（echo_* / action_*）
```

### 2.2 包结构

```
i2f.ai.std.agent.hitl
├─ HitlAgent                 对外门面 + 运行期上下文解析 + 驱动循环 + 单轮流水线 + 待投递队列/安全边界
├─ HitlAgentContext          控制面
├─ HitlAgentSession          单 Session 数据面（含 sessionId / historyList / runtimeContext / promptInjector）
├─ HitlPromptInjector        会话级额外系统提示注入器（每轮推理前回调返回 List<String>）
├─ HitlMessage / HitlRequest / HitlStructureResult
├─ event/
│   ├─ HitlAgentEvent
│   └─ HitlAgentEventType
├─ runtime/
│   ├─ HitlRuntimeContext                 运行期依赖上下文接口
│   └─ impl/
│       ├─ DefaultHitlRuntimeContext      字段式默认实现
│       ├─ DelegatingHitlRuntimeContext   委托包装器
│       └─ ContextHitlRuntimeContext      基于 IContext 的按类型解析实现
├─ internal/
│   ├─ HitlToolCallExecutor    工具执行：审批/预执行/结构化/并行/超时/顺序对齐/单工具限额/工具事件
│   ├─ HitlContextInjector     外部系统提示词/技能推荐与清单/工具过滤与 LRU 裁剪/主动 RAG 注入及对应系统消息事件
│   ├─ HitlHistoryCompactor    截断/总结/总结结果重组/历史回收/头部未配对 tool 裁剪/置顶 system 合并
│   ├─ HitlModelInvoker        单轮模型推理调用：普通 AiModel 走 generate；StreamAiModel 走流式并逐分片发射 echo_assistant_delta，结束后合并完整消息
│   └─ HitlEventEmitter        事件构造（填充 timestamp）并调用 session.fireEvent（seq/分发/隔离由会话实现）
├─ store/
│   ├─ HitlAgentSessionStore            会话持久化存储契约（store / load）
│   └─ DefaultHitlAgentSessionStore     默认文件系统实现（StdConst 持久化目录/agent-sessions/{sessionId}/data.json）
├─ tool/                      审批模型与策略、工具调用拦截器
├─ tools/                     内置工具（RecycleTools / DynamicToolLoaderTools / RagEmbeddingCache）
├─ service/                   声明式 AI 服务代理层（接口代理、注解解析与会话装配）：
│   ├─ HitlServices                     声明式服务工厂，将接口代理为声明式 AI 服务
│   ├─ HitlServiceDynamicProxyHandler   代理处理器：解析 i2f.ai.std.service.annotations.* 注解、方法参数注入与会话执行
│   ├─ HitlServiceEventConsumer         声明式服务事件消费者函数式接口
│   ├─ HitlServiceException             声明式服务异常（可获取 session / proxyHandler / toolManager）
│   ├─ HitlServiceSessionMutator        会话改写器：代理装配完成后、驱动前回调改写会话数据面
│   └─ HitlServiceToolManager           请求级工具管理器：合并 @AiTools 本地工具与基座 ToolManager、tags 过滤、@AiSkills 重定向/隐藏
├─ test/                      示例模型与演示（TestAgent.java.demo）
└─ docs/                      模块文档（plan.md / framework.md / quickstart.md / plugin.md / todo.md）
```

原则：`HitlAgent` 保留 `@Data` 访问器与 `runtimeContext` 注入点，协作类通过持有 `HitlAgent` 引用或参数调用。
结构化临时工具由 `HitlAgent.inferRound` 在进入模型推理前追加到 `modelReq.toolList`，不属于 `HitlContextInjector` 的职责。

---

## 3. 运行期上下文设计

### 3.1 接口 `HitlRuntimeContext`

全部为无参获取方法，承载 Agent 运行所需的依赖：

| 方法                 | 返回类型                | 说明                       |
|--------------------|---------------------|--------------------------|
| `model()`          | `AiModel`           | 模型实例                     |
| `toolManager()`    | `ToolManager`       | 工具管理器                    |
| `ragWorker()`      | `RagWorker`         | RAG 工作器（推荐与主动检索）         |
| `skillsTools()`    | `SkillsTools`       | 技能工具（技能清单）               |
| `jsonSerializer()` | `IJsonSerializer`   | JSON 序列化器（工具参数/结果、结构化结果） |
| `toolPool()`       | `ExecutorService`   | 工具并行执行线程池                |
| `embeddingCache()` | `RagEmbeddingCache` | 语义推荐 embedding 缓存        |

### 3.2 实现类

| 实现类                            | 行为与默认值                                                                                                                                                                                                                                                                                                                                                                           |
|--------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `DefaultHitlRuntimeContext`    | 字段式实现；`jsonSerializer` 默认 `new Json2Serializer()`；`toolPool` 默认 `HitlAgent.SHARED_TOOL_POOL`；`embeddingCache` 为 null 时 `embeddingCache()` 回退 `RagEmbeddingCache.sharedEmbeddingCache()`                                                                                                                                                                                          |
| `ContextHitlRuntimeContext`    | 字段 `context`（默认 `new ListableNamingContext()`）、`toolPool`（默认 `HitlAgent.SHARED_TOOL_POOL`）与固定回退 `fallbackJsonSerializer = new Json2Serializer()`；model / toolManager / ragWorker / skillsTools / IJsonSerializer / RagEmbeddingCache 通过 `context.getBean(类型)` 获取；jsonSerializer 未注册时返回 `fallbackJsonSerializer`；embeddingCache 未注册时返回 `RagEmbeddingCache.sharedEmbeddingCache()` |
| `DelegatingHitlRuntimeContext` | 构造要求非空 parent；7 个可空覆盖字段，非空时返回本类字段值，否则委托 parent；提供链式 `withModel` / `withToolManager` / `withRagWorker` / `withSkillsTools` / `withJsonSerializer` / `withToolPool` / `withEmbeddingCache`                                                                                                                                                                                         |

### 3.3 解析规则与两级覆盖

- **Agent 级**：`HitlAgent.runtimeContext` 默认为 `new DefaultHitlRuntimeContext()`，可通过 `setRuntimeContext` 替换为
  `ContextHitlRuntimeContext` 或自定义实现；
- **Session 级**：`HitlAgentSession.runtimeContext` 为 transient 覆盖字段，为空时回退 Agent 级上下文；非空时优先使用
  Session 级上下文；
- **解析入口**：`HitlAgent.resolveRuntime(session)` 统一执行“Session 优先，否则 Agent 自身”，Agent 自身上下文为 null
  时同步双检懒创建 `DefaultHitlRuntimeContext`；
- **典型用法**：请求级隔离通过
  `new DelegatingHitlRuntimeContext(agent.getRuntimeContext()).withModel(...).withToolManager(...)` 构建会话级上下文，避免修改共享的
  Agent 上下文；
- **Spring Boot 自动配置**：`i2f-springboot-ai-starter` 的 `AiAgentAutoConfiguration` 在 `i2f.springboot.ai.agent.enable`
  （默认 true）开启时：
    - `i2f.springboot.ai.agent.runtime-context.enable`（默认 true）且无其他 `HitlRuntimeContext` Bean 时，注册
      `new ContextHitlRuntimeContext(new SpringContext(applicationContext))`；
    - `i2f.springboot.ai.agent.hitl.enable`（默认 true）且无其他 `HitlAgent` Bean 时，创建 `HitlAgent` 并挂载可选的
      `HitlRuntimeContext` Bean（缺省则新建 `ContextHitlRuntimeContext`）。

### 3.4 共享资源

- `HitlAgent.SHARED_TOOL_POOL`：进程级共享工具线程池（core = CPU*2+2、max = CPU*4+2、队列 512、`CallerRunsPolicy`），非 daemon
  线程；
- `RagEmbeddingCache.sharedEmbeddingCache()`：进程级共享单例（`type = "dynamic-recommend"`，文件
  `StdConst.RUNTIME_TMP_DIR/embedding-cache/dynamic-recommend.json`），懒创建时 `load()` 加载本地缓存并 `run()` 启动后台
  daemon 刷盘线程（每 30 秒全量落盘）。

---

## 4. 事件系统设计

### 4.1 事件对象

```java
@Data
@NoArgsConstructor
public class HitlAgentEvent implements BaseMutator<HitlAgentEvent> {
    protected String type;      // HitlAgentEventType 常量
    protected Object data;      // 载荷，见 §4.3 事件表
    protected long seq;         // 会话内单调递增序号（从 1 开始）
    protected long timestamp;   // 发射时间戳（毫秒）
}
```

### 4.2 分发模型

- 会话持有 `protected transient List<Consumer<HitlAgentEvent>> eventConsumers`（懒初始化为 `CopyOnWriteArrayList`）。
- 会话提供便捷方法：`onEvent(Consumer<HitlAgentEvent>)`（追加并返回 session 便于链式）、
  `offEvent(Consumer<HitlAgentEvent>)`、`fireEvent(HitlAgentEvent)`（由 `internal.HitlEventEmitter` 调用）。
- `HitlEventEmitter.emit` 负责构造事件并填充 `timestamp`；`fireEvent` 在 `synchronized(this)` 内递增 `eventSeq`，仅当
  `timestamp <= 0` 时兜底填充。
- 分发方式：**同步、同线程**按注册顺序依次调用；顺序与状态变更严格一致（消费者看到的状态等于事件发生时状态）。
- 异常隔离：单个消费者抛异常被捕获丢弃，不影响其他消费者与推理流程；不自动移除故障消费者。
- 事件不落历史、不进入快照字段（`eventConsumers` transient）；需要留痕由消费者自行处理。
- 事件调用点集中在 `HitlEventEmitter`，可平滑替换为自定义事件分发器。

### 4.3 事件类型常量与映射

命名规则：回显类 `echo_` 前缀；控制类 `action_` 前缀；事件值与 ops 协议兼容，但本模块不依赖 ops 任何类型。

| 常量                         | 值                          | 类别 | 触发时机                                                                                      | data 载荷                                                                                                |
|----------------------------|----------------------------|----|-------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------|
| `ECHO_PROGRESS`            | `echo_progress`            | 回显 | 驱动阶段变化：准备上下文 / 工具调用中 / 模型推理中 / 推理完成                                                       | `String` 阶段文本                                                                                          |
| `ECHO_SYSTEM_INJECT`       | `echo_system_inject`       | 回显 | 系统消息动态注入：外部系统提示词（`HitlPromptInjector`）、技能推荐命中、主动 RAG 检索结果前置注入                             | `HitlMessage`（type=system）                                                                             |
| `ECHO_SKILL`               | `echo_skill`               | 回显 | 技能清单注入 modelReq                                                                           | `HitlMessage`（type=system）                                                                             |
| `ECHO_DYNAMIC_TOOL`        | `echo_dynamic_tool`        | 回显 | LRU 动态工具 `SYSTEM_PROMPT` 注入                                                               | `HitlMessage`（type=system）                                                                             |
| `ECHO_LRU_TOOLS`           | `echo_lru_tools`           | 回显 | LRU 裁剪完成，发射最终暴露的工具名列表                                                                     | `List<String>`                                                                                         |
| `DEFINITION_TOOL`          | `definition_tool`          | 回显 | 本轮暴露给模型的一个工具定义（逐个发射）                                                                      | `ToolDefinition`                                                                                       |
| `REQUEST_TOOL`             | `request_tool`             | 回显 | assistant 消息携带 `tool_calls` 时逐个发射                                                         | `ToolCallRequest`                                                                                      |
| `ECHO_TOOL`                | `echo_tool`                | 回显 | 一次工具调用结果回填历史时（含拒绝/超时/异常/限额占位结果）                                                           | `HitlMessage`（type=tool，`ToolMessage.request` 含调用信息）                                                   |
| `TOOL`                     | `tool`                     | 回显 | tool 消息进入 `messageList` 时                                                                 | `HitlMessage`（type=tool）                                                                               |
| `ASSISTANT`                | `assistant`                | 回显 | 模型返回的 assistant 消息写入历史时                                                                   | `HitlMessage`（type=assistant）                                                                          |
| `ECHO_INTERJECT`           | `echo_interject`           | 回显 | 待投递队列中的消息在安全边界写入历史**之前**（先回显后入列）                                                          | `HitlMessage`（追加的原始消息）                                                                                 |
| `ECHO_RECYCLE_MAP`         | `echo_recycle_map`         | 回显 | 历史回收阶段结束后 `recycleMap` 非空或发生变化                                                            | `Map<String, String>`                                                                                  |
| `ECHO_REQUEST_PAYLOAD`     | `echo_request_payload`     | 回显 | `ctx.enableEchoRequestPayload=true` 时模型调用前                                                | `AiRequest`                                                                                            |
| `ECHO_ASSISTANT_DELTA`     | `echo_assistant_delta`     | 回显 | 模型为 `StreamAiModel` 时，流式推理每个携带增量内容的分片（仅含 finishReason / usage 的空分片不发射）                    | `AssistantMessageChunk`（text / thinking / toolCallRequestList）                                         |
| `ECHO_ERROR`               | `echo_error`               | 回显 | 驱动 / 推理异常                                                                                 | `String`（异常类 + 消息）                                                                                     |
| `ECHO_USAGE`               | `echo_usage`               | 回显 | 预留：基座当前不发射（usage 由 `AssistantMessage` / `AssistantMessageChunk` 的 `usage` 字段携带）           | —                                                                                                      |
| `ACTION_RUN_STATUS`        | `action_run_status`        | 控制 | `runStatus` 变更：running / approval / summary_done / finish / limited / interrupted / error | `String`（新状态值）                                                                                         |
| `ACTION_APPROVAL_REQUIRED` | `action_approval_required` | 控制 | 本轮存在需要审批的调用，会话在 `approval` 暂停                                                             | `Map<String, Object>`：`toolCalls` = `List<ToolCallRequest>`，`approvals` = `List<HitlToolCallApproval>` |
| `ACTION_SUMMARY_DONE`      | `action_summary_done`      | 控制 | 总结结果已重组历史（默认会话在 `summary_done` 暂停；开启自动继续时保持 `running`）                                    | `HitlMessage`（type=assistant，总结消息）                                                                     |

说明：

- 上层适配层负责把上述事件翻译成前端协议，基座不依赖 `i2f-springboot-ops-starter` 任何类型；
- 工具并行执行时不在工作线程发射事件；统一在工具结果回填阶段按“消息最终写入顺序”（默认 align=true 即调用序）发射
  `ECHO_TOOL` / `TOOL`，保证事件顺序与 `messageList` 一致；
- `ECHO_SYSTEM_INJECT`、`ECHO_SKILL`、`ECHO_DYNAMIC_TOOL` 只对注入到 modelReq
  的临时系统消息发射（含外部系统提示词注入），不写入 `messageList`；
- `interrupted` 状态可由 `Thread.interrupt()` 或控制面 `HitlAgentContext.interrupt` 开关触发，均通过 `ACTION_RUN_STATUS`
  发射。

---

## 5. 单 Session 数据面设计（HitlAgentSession）

### 5.1 字段定义

| 字段                        | 类型                                         | 说明                                                                                                                         |
|---------------------------|--------------------------------------------|----------------------------------------------------------------------------------------------------------------------------|
| `sessionId`               | `String`                                   | 会话唯一标识：`createSession` 时以 `HitlAgentSession.newSessionId()` 生成（32 位小写无连字符 UUID；持久化存储索引键）                                   |
| `messageList`             | `List<HitlMessage>`                        | 当前保留的历史消息（含 user / system / assistant / tool / summary 及追加插话）                                                              |
| `historyList`             | `List<HitlMessage>`                        | 历史归档消息列表：保存截断/压缩总结替换时被丢弃的消息（按对象身份去重），保证 `historyList + messageList` 为完整历史；控制面 `enableKeepHistoryList=false` 时不保留（为 `null`） |
| `toolList`                | `List<ToolDefinition>`                     | 本轮暴露给模型的工具快照（不含结构化临时工具）                                                                                                    |
| `context`                 | `HitlAgentContext`                         | 控制面引用                                                                                                                      |
| `runStatus`               | `String`                                   | 运行状态，见 §5.3 / §6.4                                                                                                         |
| `errorMessage`            | `String`                                   | `runStatus=error` 时的异常摘要                                                                                                   |
| `pendingMessageList`      | `List<HitlMessage>`                        | 统一追加/插话待投递队列（FIFO）                                                                                                         |
| `currentInferCount`       | `int`                                      | 推理次数                                                                                                                       |
| `currentToolCallCount`    | `int`                                      | 工具调用次数                                                                                                                     |
| `lruToolNames`            | `List<String>`                             | LRU 工具名（近使用优先）                                                                                                             |
| `recycleMap`              | `Map<String, String>`                      | `ref://` 回收映射                                                                                                              |
| `toolCallApprovalList`    | `List<HitlToolCallApproval>`               | 本轮审批/拒绝表（只活一轮）                                                                                                             |
| `toolPreCalledResultList` | `List<HitlToolPreCalledResult>`            | 外部预执行结果（只活一轮）                                                                                                              |
| `structureResultTool`     | `ToolRawDefinition`                        | 结构化临时工具                                                                                                                    |
| `structureResult`         | `HitlStructureResult`                      | 结构化结果                                                                                                                      |
| `toolCallCountMap`        | `Map<String, Integer>`                     | 单工具调用次数统计                                                                                                                  |
| `toolFailureCountMap`     | `Map<String, Integer>`                     | 单工具同参数失败计数，key=`name##arguments`                                                                                           |
| `activeAction`            | `String`                                   | 当前运行序列的 action（如 `summary`），控制总结轮独占插话；暂停态保留，finish / limited / interrupted / error 时清空                                     |
| `eventSeq`                | `long`                                     | 事件序号（随快照保留，从 1 开始单调递增）                                                                                                     |
| `extensions`              | `Map<String, Object>`                      | 用户自定义扩展参数                                                                                                                  |
| `cache`                   | `transient Map<String, Object>`            | 内存自定义缓存，不参与序列化/反序列化                                                                                                        |
| `runtimeContext`          | `transient HitlRuntimeContext`             | 会话级运行期依赖上下文覆盖（为空时使用 Agent 的 runtimeContext）                                                                                |
| `running`                 | `transient boolean`                        | 单飞运行标记（受监视器保护，不参与快照）                                                                                                       |
| `mutex`                   | `transient Object`                         | 单飞监视器（懒创建，不参与序列化）                                                                                                          |
| `eventConsumers`          | `transient List<Consumer<HitlAgentEvent>>` | 事件消费者列表（懒创建 `CopyOnWriteArrayList`；由 `eventConsumers()` 提供懒初始化访问）                                                          |
| `promptInjector`          | `transient HitlPromptInjector`             | 会话级额外系统提示注入器（每轮推理构建请求时回调返回 `List<String>`，前置为 `SystemMessage` 注入并发射 `echo_system_inject`，不写入历史、不参与快照）                      |
| `pendingMessageActionMap` | `transient Map<HitlMessage, String>`       | 待投递消息对应的 action（`IdentityHashMap`，按消息实例关联，入列时写入、投递时消费；仅运行时，不参与快照）                                                          |

约定：

- 所有持久化候选状态均为 POJO / `List` / `Map`，不引入自定义状态图对象；`transient` 字段仅限运行时接线（锁、消费者、running
  标记、运行期上下文、额外系统提示注入器、待投递消息 action 关联、内存缓存）。
- 懒初始化：`ensureRuntime(session)` 在 `createSession`
  与每次驱动入口调用，补齐 `pendingMessageList`、`historyList`（`enableKeepHistoryList=true`
  时归一化为 `CopyOnWriteArrayList`，关闭时释放为 `null`）、`lruToolNames`、`recycleMap`（重建为 `ConcurrentHashMap` 并过滤
  null key/value）、
  `toolCallCountMap`、`toolFailureCountMap`、`eventConsumers`、`mutex`。
- `last()` / `structureResult()` 快捷方法保留；同时提供 `onEvent/offEvent/fireEvent`、`pendingMessages()`、
  `historyMessages()`/`historyList()`、`mutex()`、`pendingMessageActionMap()` 等便捷方法。
- 互斥与扩展便捷方法：`compute(Consumer<HitlAgentSession>)` / `computeResult(Function<HitlAgentSession, T>)` 在会话互斥锁内执行
  回调（传入当前会话）并返回结果；`getExtension()`/`getExtension(key)`/`getExtensions()`、`cache()`/`getCache()`/`cache(key, value)`/
  `getCache(key)` 提供 `extensions`/`cache` 表的非空自动懒初始化与读写，并在 `synchronized` 前先判空做双检优化（表已初始化或
  未初始化读取时不做非必要互斥）；`extension(key, value)`/`cache(key, value)` 写入在互斥锁内完成。外部调用方通过上述便捷
  方法访问，不直接使用 `synchronized(session.mutex())`。
- 会话标识：`createSession` 生成 `sessionId`（32 位小写无连字符 UUID，见 `HitlAgentSession.newSessionId()`）；手工构造或快照缺失时由
  `DefaultHitlAgentSessionStore` 在存储/加载时补齐。
- Lombok `@Data`
  对 `runtimeContext` / `mutex` / `eventConsumers` / `promptInjector` / `running` / `pendingMessageActionMap` / `cache`
  加
  `@EqualsAndHashCode.Exclude @ToString.Exclude`，避免比较/打印问题。
- 会话载体类为 `HitlAgentSession`，保持 Lombok `@Data` / `@NoArgsConstructor` 生成访问器；默认存储实现使用 `@Getter`
  生成访问器。

### 5.2 控制面（HitlAgentContext）字段

配置型字段：`enableMergeTopSystemMessage`、`enableTools`、`enableParallelToolCalls`、`toolCallMaxWaitTimeoutSeconds`、
`enableAlignToolCallResultOrder`（默认 `true`）、回收开关与阈值、LRU 开关/数量/推荐、技能开关/推荐、RAG 开关/主动检索、历史截断/总结、
`maxInferCount`/`maxToolCallCount`、`enableStructureResult`/`structureResultType`、`toolCallApprovalStrategy`、`custom`。

| 字段                                      | 默认      | 说明                                                                                                                    |
|-----------------------------------------|---------|-----------------------------------------------------------------------------------------------------------------------|
| `enableEchoRequestPayload`              | `false` | 是否发射 `ECHO_REQUEST_PAYLOAD`（调试用）                                                                                      |
| `enableKeepHistoryList`                 | `true`  | 是否保留历史归档 `historyList`：关闭后截断/总结丢弃消息不再归档并释放已有归档，节省内存（适用于自动化）                                                           |
| `enableAutoContinueSummary`             | `false` | 总结完成后是否自动继续（不暂停 `summary_done`；中断/审批仍暂停，适用于自动化）                                                                       |
| `interrupt`                             | `false` | 控制面中断开关（`volatile`）：置 `true` 后驱动在检查点以 `interrupted` 退出并发射 `action_run_status(interrupted)`；每次接口调用前自动重置                |
| `toolCallInterceptor`                   | `null`  | 工具调用拦截器（`HitlToolCallInterceptor`）：直接拦截 `ToolManager.callTool`，统一覆盖本地与 MCP 工具；为 `null` 时直接调用 manager；接口字段不随 JSON 快照恢复 |
| `maxSingleToolCallCount`                | `20`    | 单个工具名调用次数上限（`<=0` 不限制），超限返回工具错误文本占位                                                                                   |
| `maxSingleToolSameArgumentFailureCount` | `3`     | 同工具同参数失败次数上限（`<=0` 不限制），达到后直接返回错误占位不再执行                                                                               |

### 5.3 HitlRequest 与 RunStatus

- `HitlRequest`：`messageList` + 轮次语义 `action`，并定义常量接口 `HitlRequest.Action`：`String summary = "summary";`
  （总结独占轮；上层可将对应动作映射为 `summary`）。
- `HitlAgentSession.RunStatus`：`running`、`finish`、`interrupted`、`error`、`approval`、`limited`、`summary_done`。

---

## 6. 驱动模型：统一追加的插话模式

### 6.1 对外 API（HitlAgent）

```java
// 设置/替换 Agent 级运行期依赖上下文
public void setRuntimeContext(HitlRuntimeContext runtimeContext)

// 解析会话生效的运行期上下文：Session 指定优先，否则 Agent 自身（为 null 时懒创建 DefaultHitlRuntimeContext）
public HitlRuntimeContext resolveRuntime(HitlAgentSession session)

// 创建 Session（初始化数据面容器；不触发推理）
public HitlAgentSession createSession(HitlRequest request, HitlAgentContext ctx)

// 统一追加入口：消息入待投递队列；空闲则由当前线程取得单飞锁同步驱动，运行中则只入队立即返回
public HitlAgentSession append(HitlAgentSession session, HitlRequest append)

// 单条便捷追加
public HitlAgentSession appendMessage(HitlAgentSession session, HitlMessage message)

// 恢复驱动（append=null 的语义）：用于 approval 决策回填后、summary_done 归档后继续跑
public HitlAgentSession resume(HitlAgentSession session)

// 审批回填：写入 session.toolCallApprovalList（reject=true 项保留为拒绝）后自动 resume
public HitlAgentSession resolveApproval(HitlAgentSession session, List<HitlToolCallApproval> approvals)

// 一次性阻塞调用：createSession + append（供上层代理/后端自动化使用；无有效消息时不触发推理，仅初始化会话并写入 action）
public HitlAgentSession complete(HitlRequest request, HitlAgentContext ctx)

// 自动继续总结的便捷调用入口：等价于开启 enableAutoContinueSummary 后调用 complete
public HitlAgentSession completeAutoContinue(HitlRequest request)
public HitlAgentSession completeAutoContinue(HitlRequest request, HitlAgentContext ctx)
```

`drive(session)` 为内部驱动循环，`inferRound(session)` 为内部单轮流水线（不对外承诺，不承担审批门/循环）。

中断开关重置规则：`createSession` 与每次空闲态驱动接口调用前（`append` 覆盖 `appendMessage` / `resume` /
`resolveApproval`，`complete` / `completeAutoContinue` 经 `createSession + append`）会将 `ctx.interrupt` 重置为 `false`；
运行中插话的 `append` 只入队，不重置，避免清除并发中断信号。

工具调用拦截规则：`ctx.toolCallInterceptor` 非空时，`HitlToolCallExecutor` 在调用 `ToolManager.callTool` 的位置改为调用
`interceptor.callTool(request, manager)`，由拦截器决定是否委托 `manager.callTool(request)`；未设置时直接调用
`manager.callTool(request)`。拦截点位于 `ToolManager` 层，因此本地方法工具与 MCP 工具统一生效；必要时拦截器可从
`ToolCallContextHolder.get(HitlAgent.HOLDER_KEY_SESSION)` 获取当前会话。

### 6.2 单飞与队列状态机

会话锁 = `session.mutex()` 监视器 + `session.running` 标记：

```
append(session, req):
  normalize(req) → messages（过滤 null）
  synchronized(mutex):
    ensureRuntime(session)
    incoming 非空：pendingMessageList.addAll(incoming)
                    action 非空：按消息实例写入 pendingMessageActionMap
    if running: return session                       // 运行中：纯插话入队
    ctx.interrupt = false                            // 每次空闲态驱动接口调用前重置中断开关
    if !incoming.isEmpty() && runStatus in {approval, summary_done}: return session
                                                      // 暂停态且携带非空消息：只入队，等待 resolveApproval/resume
                                                      // 空消息（resume）才继续驱动
    running = true                                   // 当前线程成为驱动者
  return drive(session)                              // 在调用线程同步驱动

resume(session) = append(session, null)

drive(session):
  try:
    updateRunStatus(running)                         // 发射 action_run_status(running)
    while (true):
      runGenerateLoop(session)                       // 内部 ReAct 循环，直到出现对外暂停/结束状态
      synchronized(mutex):
        if runStatus in {approval, summary_done}:
          running = false; return session            // 暂停态：保留 activeAction
        if runStatus in {limited, interrupted, error}:
          activeAction = null; running = false; return session
        // runStatus == finish（或 null）
        activeAction = null
        if pendingMessageList.isEmpty():
          running = false; return session
        // 结束瞬间有插话入队：继续下一轮驱动（循环）
        // 其他未知状态：activeAction = null; running = false; return session
  catch (Throwable e):
    synchronized(mutex):
      session.errorMessage = ...
      session.activeAction = null
      session.runStatus = error
      session.running = false
    emit(ECHO_ERROR, ...)
    emit(ACTION_RUN_STATUS, error)
  finally:
    synchronized(mutex): running = false
```

关键语义：

- **无丢失唤醒**：入队与 `running` 判定在同一个 `synchronized(mutex)` 内完成；驱动者在判定退出前同样在锁内检查
  `pendingMessageList`，避免“刚判空就入队但拿不到锁”的窗口。
- **暂停态不自动续跑**：`approval`（等待审批）、`summary_done`（等待归档/继续）期间 `append` 只入队不驱动；必须由
  `resolveApproval` / `resume` 显式触发。其余状态（`finish` / `limited` / `interrupted` / `error`）再次 `append` 即开启新驱动序列。
- **同步阻塞边界**：空闲时调用 `append` 的线程同步执行直到下一暂停点或 `finish`；因此后端自动化直接 `complete()`
  即可阻塞拿到结果；前端 SSE 适配层把 `append` 放在工作线程执行并同步消费事件流。
- 中断检查：`runGenerateLoop` 每轮顶部与 `inferRound` 之后检查 `Thread.currentThread().isInterrupted()`
  与控制面 `ctx.isInterrupt()`，命中后置 `interrupted`
  并发射 `action_run_status(interrupted)`；`HitlAgentContext.interrupt` 为 `volatile` 保证跨线程可见性，并在每次接口调用前重置（见
  §6.1）。

### 6.3 安全边界与待投递消息消费

`isInterjectSafeBoundary(messageList)`：

- 取最后一条**标准类型**消息（跳过 `summary` 等非标准消息）；
- 若为 `assistant` 且 `toolCallRequestList` 非空 → **不安全**（等待工具结果，保证 `assistant(tool_calls)` 后紧跟同序
  `tool` 消息）；
- 其余情况（user / system / tool / 无 tool_calls 的 assistant / 空列表）→ 安全。

`drainPendingMessages(session, targetList)`：

1. `pendingMessageList` 为空 → 返回；
2. 若处于总结独占轮（`activeAction == summary` 或当前消息列表含 `summary` 类型消息）→ **不投递**，保留队列等待；
3. 若 `!isInterjectSafeBoundary(session.messageList)` → 不投递，等待下一安全边界；
4. 取出队列全部消息（FIFO，一次取完）并清空队列；
5. 对每条消息：**先发射 `ECHO_INTERJECT`**（data=原始 `HitlMessage`），再写入 `session.messageList` 与当前 `targetList`（非
   null 时）；
6. 若本条携带 action（由 `append` 时传入的 `HitlRequest.action` 决定）：非空则写入 `session.activeAction`。

消费时机（每轮 `inferRound` 内两处）：

- **轮次开始**：`drainPendingMessages(session, null)`，先消费队列再转换消息、进行技能/工具/RAG 推荐（保证首轮追加的用户消息能参与推荐与上下文计算）；
- **工具执行之后**：本轮工具执行追加工具结果后（完成配对、安全边界成立），在 `recycleToolMessage` 之后、
  `mergeTopSystemMessage` / 模型调用之前调用 `drainPendingMessages(session, modelReq)`。

总结轮独占：

- 自动总结：`truncateOrCompressMessageList` 插入 `summary` 消息后，只要 `messageList` 中仍存在 `summary` 类型消息，
  `drainPendingMessages` 均跳过；
- 显式 action：`HitlRequest.Action.summary` 设置 `session.activeAction=summary`，该运行序列（含其后工具续跑轮）不投递插话；暂停态保留
  `activeAction`，在序列进入 `finish` / `limited` / `interrupted` / `error`（或未知状态）时由 `drive` 清空。

### 6.4 审批 / 总结 / 结构化恢复契约

| 场景    | 暂停状态                                                      | 控制事件                                                                | 外部动作                                | 恢复方式                                                                                                                  |
|-------|-----------------------------------------------------------|---------------------------------------------------------------------|-------------------------------------|-----------------------------------------------------------------------------------------------------------------------|
| 工具审批  | `approval`                                                | `action_approval_required`（toolCalls + 预置审批表） + `action_run_status` | 决定批准/拒绝                             | `resolveApproval(session, approvals)`（拒绝项 `reject=true`，其余放行；空列表=全部批准）或直接设置 `session.toolCallApprovalList` 后 `resume` |
| 会话总结  | `summary_done`（默认）或内部自动继续（开启 `enableAutoContinueSummary`） | `action_summary_done`（总结 assistant 消息） + `action_run_status`（仅暂停时）  | 归档/打印压缩结果                           | 默认 `resume(session)`；开启自动继续时无需外部操作，直接基于已重组历史继续下一轮推理（中断/审批仍暂停）                                                         |
| 结构化输出 | 不暂停                                                       | —                                                                   | —                                   | 内部自我续跑，最终从 `session.structureResult()` 取值                                                                             |
| 异常    | `error`                                                   | `echo_error` + `action_run_status(error)`                           | 读取 `errorMessage`                   | 新输入重新 `append`                                                                                                        |
| 限额/中断 | `limited` / `interrupted`                                 | `action_run_status`                                                 | 控制面置 `ctx.setInterrupt(true)` 可中断运行 | 新输入重新 `append`（调用前自动重置中断开关）                                                                                           |

审批表 / 预执行表只活一轮：`inferRound` 末尾清空 `toolCallApprovalList` / `toolPreCalledResultList`。
`action_approval_required` 的 `approvals` 为预置表（需审批项 `reject=true`、无需审批项 `reject=false`），外部只需回填拒绝项（或通过
`resolveApproval` 统一写入）。

### 6.5 单工具限额与失败熔断

在 `HitlToolCallExecutor` 的每个非结构化调用任务内：

1. 执行前先查 `toolFailureCountMap[name##arguments]`：当 `maxSingleToolSameArgumentFailureCount > 0` 且计数达到上限时，直接返回占位错误文本
   `error, tool [name] call failure count exceed limit count, please check arguments.`；
2. 当 `maxSingleToolCallCount > 0` 时执行前递增 `toolCallCountMap[name]`，超过上限时返回占位错误文本
   `error, tool [name] call count exceed limit count.`（`<=0` 不递增也不限制）；
3. 执行抛异常时 `toolFailureCountMap[name##arguments]` +1；审批拒绝直接返回拒绝占位、结构化临时工具调用均不累计失败次数；
4. 与全局 `maxToolCallCount` / `maxInferCount` 并存（`prepareCalls` 递增 `currentToolCallCount`，达到 `maxToolCallCount`
   时向审批表追加拒绝项）；占位结果同样生成 `ToolMessage` 保证配对，并走正常的事件发射与顺序回填。

### 6.6 上层代理接入能力

- `HitlAgent.complete(request, ctx)`：一次性阻塞调用，等价 `createSession + append`；
- `HitlAgentContext.enableSkills` + `skillsTools()` 可做方法级技能开关；
- 结构化返回：`ctx.enableStructureResult=true` + `structureResultType=方法返回类型`，完成后从
  `session.structureResult().getData()` 取结果，代理侧再反序列化/转换；
- system/user 提示词模板与参数拼装、返回类型分派（`HitlAgentSession` / `HitlMessage` / `CharSequence` / 结构化类型）由代理适配层实现。

---

## 7. 单轮流水线与事件发射点

`inferRound(session)` 顺序（序号即执行序，★ 为事件点）：

```
0)  resolveRuntime(session) 获取本轮生效运行期上下文
1)  ensureRuntime(session)（含 session.recycleMap 归一化：重建 ConcurrentHashMap 并过滤空值）
2)  注入 ToolCallContextHolder：request / ctx / session / modelReq
3)  ★ ECHO_PROGRESS("准备上下文...")
    → 轮首安全边界：drainPendingMessages(session, null)            ★ ECHO_INTERJECT（先回显后入列）
4)  消息转换（HitlMessage → AiMessage，跳过 null 与 toAiMessage() 为 null 的项）
5)  外部系统提示词：session.promptInjector() 非空时回调 inject(session)
      → 返回 List<String>，忽略 null/空白项，逆序 add(0, SystemMessage)
        （先执行的排在最靠近对话消息的末尾；返回列表顺序与最终 system 顺序一致）
                                                                ★ ECHO_SYSTEM_INJECT × N
6)  主动 RAG：enableRags && enablePositiveRag && runtime.ragWorker() != null
      && 最后一条 std 消息为 user 时检索
      → 结果以 SystemMessage 前置注入                                 ★ ECHO_SYSTEM_INJECT
7)  技能：enableSkills && enableTools && runtime.skillsTools() != null 时
      a. recommendSkills()：判空 ragWorker/model
         命中时 add(0, SystemMessage)                            ★ ECHO_SYSTEM_INJECT
      b. 技能清单：convertSkillDefinitionsAsSystemPrompt → add(0, ...)
                                                                  ★ ECHO_SKILL
8)  工具：enableTools 时
      a. 收集 runtime.toolManager().listTools()
      b. filterTools()：LRU 保留/推荐/淘汰 + 框架固定工具（LinkedHashSet 去重）
      c. 逐个发射暴露工具定义                                  ★ DEFINITION_TOOL × N
      d. enableLruTools 时 SYSTEM_PROMPT add(0, ...)           ★ ECHO_DYNAMIC_TOOL
      e. filterTools 后发射最终暴露的工具名（LRU 开关开启时）          ★ ECHO_LRU_TOOLS
9)  HitlToolCallExecutor.execute()：执行历史末条 assistant(tool_calls)
      - 开头                                                    ★ ECHO_PROGRESS("工具调用中...")
      - prepareCalls：更新 LRU、递增 currentToolCallCount，达 maxToolCallCount 追加拒绝审批项
      - 幂等跳过已执行 id / 审批表判定 / 外部预执行结果 / 结构化临时工具 / 单工具限额与失败熔断
      - 控制面 toolCallInterceptor 非空时拦截 `ToolManager.callTool`（传入 request / manager），否则直接调用；异常生成错误占位并计失败
      - 并行池执行（enableParallelToolCalls=true 时提交 runtime.toolPool()，CallerRuns）或当前线程串行；超时生成占位
      - 结果按对齐开关回填（默认 align=true 按调用序；先清理预置同 id tool 消息）
                                                                  ★ ECHO_TOOL + TOOL（按回填顺序逐个）
      - 回填本次动态加载的工具至 lruToolNames 头部
10) HitlHistoryCompactor.recycleToolMessage()（使用 session.recycleMap）  ★ ECHO_RECYCLE_MAP（map 非空或变化时）
11) 工具执行后安全边界：drainPendingMessages(session, modelReq)             ★ ECHO_INTERJECT（recycle 之后、merge/模型调用之前）
12) mergeTopSystemMessage()（enableMergeTopSystemMessage 时合并置顶，包裹 <system_scope>）
13) session.toolList ← modelReq.toolList 快照（不含结构化临时工具）
14) 结构化：session.structureResultTool != null 时追加到 modelReq.toolList
15) ctx.enableEchoRequestPayload 时                              ★ ECHO_REQUEST_PAYLOAD
16) ★ ECHO_PROGRESS("模型推理中...") → HitlModelInvoker.invoke(session, modelReq)
      - model instanceof StreamAiModel：
          stream(modelReq, consumer) 流式回调
          → 每个携带增量内容的分片                              ★ ECHO_ASSISTANT_DELTA × N
          → StreamChunkMergeHelper.merge + fromChunk 合并为完整 AssistantMessage
      - 普通 AiModel：model.generate(modelReq)
      → assistant 追加进 modelReq 与 session.messageList        ★ ASSISTANT
      → 含 tool_calls 时逐个发射                               ★ REQUEST_TOOL × N
      →                                                         ★ ECHO_PROGRESS("推理完成")
17) 清空 session.toolCallApprovalList / toolPreCalledResultList（保留计数/recycleMap/lruToolNames/structureResult）
```

`runGenerateLoop(session)` 每轮判定：循环顶部检查中断 / 推理上限 / 工具上限；`inferRound`
之后先检查中断，再检查工具上限、总结结果、历史压缩、审批、完成/结构化：

- 中断 / 推理上限 / 工具上限 → 置 `interrupted` / `limited` 退出；
- `resolvedSummaryResult` 命中 → 已重组历史并发射 `action_summary_done`；默认置 `summary_done` 退出（并发射
  `action_run_status`），`enableAutoContinueSummary=true` 时保持 `running` 直接 continue；
- `truncateOrCompressMessageList` 命中 → 内部 continue（不改变对外状态）；
- 审批判定 `onToolCallsApproval` 命中 → 置 `approval` 退出（发射 `action_approval_required` + `action_run_status`）；
- 无 tool_calls 的 assistant → 若 `handleStructureResult` 命中则注入指令内部 continue；否则置 `finish` 退出；
- 所有对外状态变更处统一：设置 `session.runStatus` → `action_approval_required/action_summary_done`（如有）→
  `action_run_status`。

事件顺序约定：同一轮内，先 `ECHO_PROGRESS("准备上下文...")` / `ECHO_INTERJECT`（注入前），再注入类事件（外部系统提示词注入
`ECHO_SYSTEM_INJECT` 最先执行、随后主动 RAG 与技能推荐/技能清单，再工具定义与 LRU 事件），再模型请求相关（
`ECHO_REQUEST_PAYLOAD`），再流式增量 `ECHO_ASSISTANT_DELTA`（仅 `StreamAiModel`，多个）与 `ASSISTANT` / `REQUEST_TOOL`
；下一轮工具执行回填时再发 `ECHO_TOOL` / `TOOL`；状态事件在退出暂停点/结束时发。

---

## 8. 持久化

`HitlAgentSessionStore` 抽象与 `DefaultHitlAgentSessionStore` 文件系统实现（默认根目录
`StdConst.RUNTIME_PERSIST_DIR/agent-sessions`，会话文件 `{sessionId}/data.json`
）。存储契约、快照范围、不可恢复字段与恢复使用方式统一见 [framework.md](./framework.md) §12
与 [quickstart.md](./quickstart.md) §12。

---

## 9. 测试计划（单元测试待补齐）

无网络依赖，使用假 `AiModel` + 假 `ToolManager`：

1. `createSession` 初始化与空 ctx 兜底；`action` 字段传入；
2. `append` 空闲同步驱动 vs 运行中入队（并发线程模拟单飞，验证无丢失唤醒、无重复驱动）；
3. 安全边界：`assistant(tool_calls)` 未配对时插话不投递；工具结果回填后队列全量 FIFO 投递，`ECHO_INTERJECT` 先于历史写入；
4. 总结轮独占：`summary` 消息存在 / `activeAction=summary` 时插话不投递；`summary_done` 后 `resume` 恢复；
   `enableAutoContinueSummary=true` 时总结完成后自动继续不暂停，且中断/审批仍暂停；终止/finish 后
   `activeAction` 清空；
5. 审批：`approval` 暂停 → `action_approval_required` 载荷完整 → `resolveApproval` 拒绝项生效 → `resume` 继续；驳回/超时/异常均生成
   tool 占位；
6. 单工具限额与同参数失败熔断占位结果；
7. 并行工具结果顺序（align=true 默认）、工具事件顺序与消息顺序一致；
8. 事件：seq 递增、消费者异常隔离、事件顺序与状态一致；
9. 结构化输出：内部续跑直到取到 `structureResult`；`enableStructureResult=false` 行为；
10. `RunStatus.error`：模型抛异常 → `echo_error` + `action_run_status(error)` + `errorMessage`；
11. 历史：`trimHeadUnpairedToolCalls` 边界、主动 RAG 前置 SystemMessage、`recommendSkills` 无 ragWorker 不 NPE、`ref://`
    回收映射与 `ECHO_RECYCLE_MAP`、`historyList` 归档完整性；
12. 流式模型：`StreamAiModel` 走 `stream` 回调发射 `ECHO_ASSISTANT_DELTA`（仅含 finishReason / usage 的空分片不发射），合并结果与
    `generate` 一致；普通 `AiModel` 不发射；
13. 运行期上下文：`DefaultHitlRuntimeContext` 默认值与回退、`ContextHitlRuntimeContext` 容器解析与回退、
    `DelegatingHitlRuntimeContext` 非空覆盖、`resolveRuntime(session)` 的 Session 优先规则与懒创建；
14. 中断开关：`ctx.setInterrupt(true)` 触发 `interrupted` + `action_run_status(interrupted)`
    （循环顶部与推理后检查均命中）；每次接口调用前自动重置（空闲 `append` / `resume` / `resolveApproval` / `createSession`
    ），运行中插话不误清并发中断信号。
15. 工具拦截器：`ctx.setToolCallInterceptor((req, manager) -> ...)` 拦截 `ToolManager.callTool`（本地方法与 MCP
    工具统一生效）；拦截器可改写请求、短路返回或委托 `manager.callTool`；异常生成错误占位并计入同参数失败熔断；未设置时直接调用
    manager。
16. 历史归档开关：`enableKeepHistoryList=true`（默认）时截断/总结丢弃消息追加到 `historyList`；置为 `false`
    时不归档、`historyList` 保持为 `null`，已有归档在 `ensureRuntime` 时释放。
17. 外部系统提示词：`session.setPromptInjector(...)` 返回多个提示词时最终 system 消息顺序与返回列表一致（逆序 `add(0)`），
    null/空白项被忽略；不写入 `messageList`；逐条发射 `ECHO_SYSTEM_INJECT`；位于注入区末尾、最靠近对话消息（在技能/工具/RAG
    提示词之后）。

---

## 10. 独立测试工程与回归测试入口（i2f-tools/i2f-tools-hitl-test）

### 10.1 定位与边界

- 目录：`i2f-tools/i2f-tools-hitl-test/`，**不纳入** `i2f-tools/pom.xml` 的默认 `modules`，不影响根工程常规构建。
- 用途：验证 `i2f-ai-std` 中 `i2f.ai.std.agent.hitl` 的编译与真实模型运行效果，作为修改 `hitl` 包后的快速冒烟 / 集成回归入口。
- 依赖方式：通过 `<classifier>fat</classifier>` 依赖根工程已 `install` 到本地 Maven 仓库的胖包，避免与 jdk 模块的依赖边界冲突：
    - `i2f-ai-std`（被测模块）
  - `i2f-ai-rest-openai`（`HttpOpenAiAiModel` / `HttpOpenAiStreamAiModel` / `HttpOpenAiModelStreamApi` /
    `HttpOpenAiRagEmbeddingModel`）
      - `i2f-environment-impl`（`SystemAdditionalEnvironment`）
      - `i2f-form`（`DialogBoxes`，交互版 `TestAgent` 使用）
      - `i2f-springboot-ops-starter`（`CommandTools` / `DatetimeTools` / `LocalFileTools`）
- 源码说明：
    - `HitlSmokeTest`：脚本化冒烟入口（`chat` / `structure` / `persist` / `stream`），逐条打印事件与最终结果；`persist` 固定
      `sessionId=fixed-session-structure-001`，结构化完成后写入默认存储并加载校验；`stream` 使用 `HttpOpenAiStreamAiModel`
      驱动模型流式推理，事件监听把 `echo_assistant_delta` 交给 `StreamStepPrinter` 实现打字机分步输出，其余事件前先
      `finishLine()` 再走 `HitlTestLog.event(event)`，避免打字机内容与事件日志粘连；
    - `StreamStepPrinter`：流式增量分步打印机，`step` / `currStep` 初始 `start`，分片含 `thinking` 时 `currStep=think`、含
      `text` 时 `currStep=content`，`currStep != step` 时输出分割行 `============` + `currStep ...`（如 `think ...` /
      `content ...`）并推进 `step`，同时累加 thinking/text 用于断言；
    - `TestAgent`：与 `i2f-ai-std` 的 `TestAgent.java.demo` 对应的交互演示；`createAgent(boolean useStreamModel)` 可选择流式模型（
      `true` 时使用 `HttpOpenAiStreamAiModel`），默认 `createAgent()` 为非流式；
    - `gui` 包：Swing GUI 验证台（`HitlGuiApp` / `HitlGuiFrame` / `SessionConfigPanel` / `ApprovalPanel` /
      `EventStreamPanel` / `ChatTranscriptPanel` / `GuiRenderUtil` / `GuiHitlAgentFactory`
      ），覆盖新建会话、多轮对话与运行中插话、实时事件流、审批面板、summary_done 恢复、结构化结果展示、会话保存/加载与诊断信息；
    - `HitlTestLog`：标准输出/标准错误双写、按日分片日志文件、事件标准输出统一格式与敏感字段脱敏；
    - `DateVo`：结构化输出示例模型。

### 10.2 回归执行步骤（JDK 8 + 离线 Maven）

1. 前置环境变量（需提前在系统中配置，供真实模型/embedding 调用）：
    - `DASHSCOPE_OPENAI_URL`
    - `DASHSCOPE_API_KEY`

2. 修改 `i2f-ai-std` 后，先在仓库根目录重新 `install` 被依赖模块（含 fat 附件）到本地仓库：

```powershell
$env:JAVA_HOME="C:\Java\jdk1.8.0_201"
$env:Path="C:\Java\jdk1.8.0_201\bin;"+$env:Path
& 'C:\home\maven\apache-maven-3.6.3\bin\mvn.cmd' -o -pl i2f-jdk/i2f-ai-std,i2f-jdk/i2f-ai-rest-openai,i2f-jdk/i2f-environment-impl,i2f-jdk/i2f-form,i2f-springboot/i2f-springboot-ops-starter -am -DskipTests install
```

3. 编译/打包测试工程（生成可执行胖包 `i2f-tools/i2f-tools-hitl-test/target/i2f-tools-hitl-test.jar`，主类
   `HitlSmokeTest`）：

```powershell
& 'C:\home\maven\apache-maven-3.6.3\bin\mvn.cmd' -o -f i2f-tools\i2f-tools-hitl-test\pom.xml -DskipTests package
```

4. 执行回归用例（在仓库根目录运行，工作目录决定日志相对路径）：

```powershell
# 非交互冒烟：多轮对话 + 自动工具调用（DatetimeTools）
java "-Dfile.encoding=UTF-8" -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar chat

# 非交互冒烟：结构化输出（DateVo）
java "-Dfile.encoding=UTF-8" -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar structure

# 非交互回归：固定 sessionId 的结构化完成后序列化/加载（DefaultHitlAgentSessionStore）
java "-Dfile.encoding=UTF-8" -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar persist

# 非交互冒烟：流式模型（HttpOpenAiStreamAiModel）+ 打字机 step 分步输出（start → think → content）
java "-Dfile.encoding=UTF-8" -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar stream

# 图形化交互验证（Swing GUI 验证台）
java "-Dfile.encoding=UTF-8" -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar gui
```

交互式演示 `i2f.ai.std.agent.hitl.test.TestAgent` 依赖图形弹窗（`DialogBoxes`）与完整依赖类路径，建议在 IDE
中直接运行；非交互回归统一使用上述胖包命令。

### 10.3 运行日志与事件跟踪

测试工程启动时通过 `HitlTestLog` 将标准输出/标准错误同时双写到控制台与日志文件；事件系统通过 `HitlTestLog.event(event)`
输出，完整保留事件载荷（不截断）：

- 目录：`StdConst.RUNTIME_TMP_DIR` 即 `runtime/tmp`（相对当前工作目录）下的 `hitl-test/`；
- 按日分片文件：`runtime/tmp/hitl-test/hitl-test-yyyy-MM-dd.log`；
- 编码 UTF-8，同一天多次运行追加写入，每次运行以 `========== HitlTest run start/end [...] mode=... ==========` 分隔；
- 事件行格式：`[event#序号][HH:mm:ss.SSS] 事件类型 => 事件载荷`，便于按日期直接 grep 跟踪事件序列；
- 事件载荷中的 `apiKey` / `secret` / `password` / `token` 等敏感字段在输出前脱敏为 `***`。

### 10.4 回归检查参考

- 进程正常退出（退出码 0），日志文件新增本次运行的 start/end 分隔段；
- `chat`：两轮对话均 `runStatus=finish`，首轮触发 `get_current_datetime` 工具调用并回填；事件序列包含
  `echo_progress(准备上下文...) → echo_interject → definition_tool → echo_dynamic_tool → echo_lru_tools → echo_progress(模型推理中...) → assistant → request_tool → echo_progress(推理完成) → action_run_status(finish)`
  以及下一轮 `echo_progress(工具调用中...) → echo_tool → tool → ... → action_run_status(finish)`；
- `structure`：`structureResult` 输出
  `{"data":{"year":...,"month":...,"day":...,"hour":...,"min":...,"sec":...},"success":true,"message":null}` 形态；
- `persist`：固定 `sessionId=fixed-session-structure-001`，结构化完成后写入
  `runtime/persist/agent-sessions/{sessionId}/data.json`；加载后 `sessionId` / `runStatus` / `messageList` /
  `historyList` / `structureResult` / 末条消息内容与保存前一致；恢复后重新注入审批策略并追加「回复：收到」可继续运行至
  `finish`，再次保存/加载一致，输出 `persist regression PASS`（接口/Class 类型控制面字段无法由 JSON 还原，由使用方重新注入）；
- `stream`：`runStatus=finish`，`deltaCount > 0`，`stepHistory` 包含 `content`（通常为 `[think, content]`），日志中可见
  `============` / `think ...` 与 `============` / `content ...` 分割行以区分思考内容与正文内容，最终 `assistant` 文本与
  `StreamStepPrinter` 累加的 delta 文本完全一致；
- 日志中不应出现明文密钥（如 `sk-` 前缀），仅保留脱敏后的 `***`。
