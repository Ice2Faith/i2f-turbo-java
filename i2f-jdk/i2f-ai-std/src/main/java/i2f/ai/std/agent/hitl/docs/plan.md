# HitlAgent 通用 Agent 底座 —— 需求与实施计划（v2）

> 状态：**已实施完成（阶段 A~E 编码与编译校验通过，单测暂缓）**（`i2f-ai-std` / `i2f.ai.std.agent.hitl`）。
> 定位：`HitlAgentContext` = 控制面（配置 / 开关 / 策略 / 限额阈值）；
> `HitlAgentSession` = 单 Session 数据面（正式会话载体，原 `HitlAgentResponse` 已重命名）；
> `HitlAgent` = 无状态引擎（对外门面 + 驱动循环）。
> 目标：复刻 `OpenAiOpsController` + `assets/ops/open-ai/index.html` 的单 Session 场景作为通用基座，
> 服务前端交互式（SSE 适配层后续接入）、后端自动化（`complete` / `append`）、HITL 人工审批（`approval` 暂停-恢复）。
> 基线为内存态；所有状态用通用数据结构（List/Map）承载，已提供 `HitlAgentSessionStore`
> 抽象与默认文件系统实现 `DefaultHitlAgentSessionStore`（见 §9）。
> 本轮**暂不纳入**：流式输出（打字机）、多模态、工具的多模态返回（特殊返回类型）、工具的异步任务。
> 本轮**不要求**兼容旧 `AiAgent` / `AiService` 实现；旧实现后续按新基座迁移重写，基座侧只做必要预埋。
>
> 依赖边界：`i2f-jdk/*` 只依赖 JDK 能力与 jdk 模块内既有模块，不引入三方依赖；本次实施未改动 `i2f-ai-std/pom.xml`，`hitl`
> 包仅使用 `java.*` / `javax.*` / `i2f.*` / `lombok.*`。
>
> 编译校验环境：JDK 8（`C:\Java\jdk1.8.0_201`）+ Maven 离线模式：`mvn -o -pl i2f-jdk/i2f-ai-std -am -DskipTests compile`
> （Reactor 33 模块 BUILD SUCCESS）。

---

## 0. 已确认决策（来自问答）

| #   | 决策点          | 结论                                                                                                                                                         |
|-----|--------------|------------------------------------------------------------------------------------------------------------------------------------------------------------|
| D1  | 单 Session 载体 | `HitlAgent.prepare` 重命名为 `HitlAgent.createSession`（旧名移除）；会话载体原 `HitlAgentResponse` 已重命名为 `HitlAgentSession`；外部统一通过 `append` 追加消息驱动                         |
| D2  | 事件系统形态       | 统一事件对象 `HitlAgentEvent{type,data,seq,timestamp}` + 简单 `Consumer<HitlAgentEvent>` 列表；基座保持简单，后续再抽象为事件分发器接口                                                   |
| D3  | 事件命名风格       | 沿用 ops 已有事件值（如 `echo_progress`、`echo_tool`、`echo_system_inject`），但实现抽离 ops 依赖；基座新增事件采用**大类前缀法**：`echo_`=回显类、`action_`=控制类                                  |
| D4  | 单 Session 范围 | 全量覆盖：事件系统与 echo 回显、插话队列与安全边界、单飞锁与续跑调度、审批/总结/结构化恢复契约                                                                                                        |
| D5  | 运行时状态归属      | 原 `HitlAgentContext` 中的运行时可变状态（计数、审批表、预执行表、recycleMap、lruToolNames、structureResult 等）全部迁到 `HitlAgentSession` 数据面                                           |
| D6  | 驱动与单飞模型      | **统一为追加的插话模式**：一切输入经 `append` 进入待投递队列；空闲时由当前调用线程取得单飞锁并同步驱动，运行中只入队由运行驱动在安全边界消费；不再单独提供 `next`                                                                |
| D7  | 插话投递策略       | 每个安全边界将队列中全部待投递消息按 FIFO 一次性插入；总结轮独占不投递                                                                                                                     |
| D8  | 旧实现吸纳        | 吸纳旧 `AiAgent`/`AiService` 中：单工具调用次数上限 + 同参数失败熔断；为 `AiServiceDynamicProxyHandler` 后续重构预留声明式调用支撑（一次性 `complete`、请求级 extraTools、结构化返回）；**不做**标签过滤链、工具拦截器、中断开关 |
| D9  | 持久化策略        | 初版不落盘；全部状态用通用数据结构（List/Map）承载；后续已补充 `HitlAgentSessionStore` 抽象与 `DefaultHitlAgentSessionStore` 文件存储（见 §9）                                                  |
| D10 | 测试节奏         | 单元测试暂缓，先完成编码（多模块编译慢）；测试计划保留在 §11 供编码收尾后执行                                                                                                                  |

---

## 1. 现有实现基线（M0）

### 1.1 已具备能力

| 组件                                                                    | 能力                                                                                                       |
|-----------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------|
| `HitlAgent`                                                           | 单轮流水线 `infer`、循环编排 `generate`、外部驱动 `prepare/next`、结构化输出、技能/工具语义推荐、LRU 工具、历史截断/总结、工具结果 `ref://` 回收、并行工具调用 |
| `HitlAgentContext`                                                    | 工具 / 审批 / 回收 / LRU / 技能 / RAG / 历史 / 限额 / 结构化 / system 合并 / custom 开关与配置                                 |
| `HitlAgentSession`                                                    | `messageList`、`toolList`、`context`、`runStatus`（finish/interrupted/error/approval/limited/summary_done）   |
| `HitlMessage` / `HitlRequest`                                         | user / assistant / system / tool 四标准类型 + `summary` 扩展类型                                                  |
| `tool.HitlToolCallApprovalStrategy`                                   | 审批策略接口 + `AnyTagAllow…`（默认，`auto` tag 放行）+ `FullAccess…`                                                 |
| `tools.RecycleTools` / `DynamicToolLoaderTools` / `RagEmbeddingCache` | 基座内置回收协议、动态工具清单、embedding 缓存                                                                             |
| `test/TestAgent.java.demo`                                            | 独立工程验证：基础对话、审批、总结、结构化输出                                                                                  |

### 1.2 不可违背的既有契约

1. `infer` 执行的是**历史末条 `assistant(tool_calls)` 中记录的工具调用**，不是本轮模型输出的 `tool_calls`；授权窗口在两次推理之间。
2. **已执行的调用幂等跳过**：`callTools` 从尾部向前连续扫描 `tool` 消息收集 id，命中即跳过。
3. 运行状态全部挂在 Session 数据面（消息 + 运行时状态）上，外部恢复必须回传同一 Session。
4. 审批表 / 预执行表只活一轮：`infer` 结束时清空 `toolCallApprovalList` / `toolPreCalledResultList`
   ，保留计数、`recycleMap`、`lruToolNames`、`structureResult`。
5. 审批策略 fail-closed：`def == null` 或工具无 tag → 需要审批。
6. 提前回收、LRU、结构化依赖外部注册内置工具：`RecycleTools`、`DynamicToolLoaderTools` 由使用方注册进 `ToolManager`，基座不主动装载。

### 1.3 已知缺陷（本轮一并收口）

| 编号    | 缺陷                                                       | 本轮处理                                                                         |
|-------|----------------------------------------------------------|------------------------------------------------------------------------------|
| P0-4  | 并行工具结果顺序不确定                                              | `enableAlignToolCallResultOrder` 默认改为 `true`；工具事件按最终消息顺序发射                   |
| P0-5  | 无可观测出口（事件 / 流式）                                          | 事件系统落地（本轮）                                                                   |
| P0-6  | 无会话 / 运行态载体                                              | `HitlAgentSession` 升级为单 Session 数据面 + 待投递队列 + 单飞锁                            |
| P1-9  | `trimHeadUnpairedToolCalls` 删除边界 off-by-one + 误删非 std 消息 | 修正删除边界（含 `trimHeadIdx`），遇非 std 消息即停止推进                                       |
| P1-11 | 主动 RAG 注入位置与检索判定不一致                                      | 仅最后一条 std 消息为 user 时检索；结果改为前置 `SystemMessage` 并发射 `echo_system_inject`       |
| P1-12 | 审批不全即执行（直调 `infer` 路径）                                   | 文档明确 `infer` 不承担审批门；对外统一经 `append/resume` 驱动                                 |
| P1-13 | 恢复契约未 Javadoc 化、`RunStatus.error` 未使用                    | `createSession/append/resume/resolveApproval` 补 Javadoc；驱动外层 catch → `error` |
| P1-14 | `recommendSkills` 未判空 `ragWorker` → NPE                  | 补 `ragWorker` / `model` 判空                                                   |
| P2-1  | LRU 裁剪 O(n²) 线性判定 + 固定工具靠名称后缀匹配                          | 用 `LinkedHashSet` 去重；固定工具识别抽常量后缀判断                                           |
| P2-2  | 结构化 / LRU / 推荐无单测；两处重建 resp 瞬时 runStatus                 | 统一状态机，只在对外状态迁移点设置并发射事件；单测后补                                                  |
| P2-3  | `embeddingCache` 字段级启动 daemon 线程 + 30s 全量落盘              | 改为可注入；默认懒创建共享单例                                                              |

---

## 2. 目标架构与职责切分

### 2.1 三层模型

```
HitlAgent（无状态引擎 / 对外门面）
  ├─ 持有可注入组件：model / toolManager / ragWorker / skillsTools / jsonSerializer / toolPool / embeddingCache
  ├─ 对外 API：createSession / append / resume / resolveApproval / complete
  └─ 内部：单飞驱动循环 + 协作组件（工具执行 / 上下文注入 / 历史压缩 / 事件发射）

HitlAgentContext（控制面，会话创建时注入）
  └─ 只放配置、开关、策略、限额阈值、请求级 extraTools、custom

HitlAgentSession（单会话数据面）
  ├─ 历史消息 / 工具快照 / 控制面引用 / runStatus / errorMessage
  ├─ 运行态：计数、lruToolNames、recycleMap、审批表、预执行表、structureResult、单工具计数
  ├─ 待投递队列 pendingMessageList（统一追加/插话）
  ├─ 运行控制：running 标记 + 监视器锁（transient）、eventSeq
  └─ 事件消费者：List<Consumer<HitlAgentEvent>>（transient，运行时接线）

event/
  ├─ HitlAgentEvent       统一事件对象
  └─ HitlAgentEventType   事件类型常量（echo_* / action_* + ops 已有值）
```

### 2.2 模块拆分（满足单文件 ≤1000 行、单函数 ≤100 行）

现 `HitlAgent.java` 约 1444 行，超规范上限；本轮按职责拆分到 `internal/` 子包（保持包内可见 / protected）：

```
i2f.ai.std.agent.hitl
├─ HitlAgent                 对外门面 + 驱动循环 + 事件发射入口（实际 963 行，≤1000 行上限）
├─ HitlAgentContext          控制面
├─ HitlAgentSession         单 Session 数据面（含 sessionId / historyList）
├─ HitlMessage/HitlRequest/HitlStructureResult
├─ event/
│   ├─ HitlAgentEvent
│   └─ HitlAgentEventType
├─ internal/
│   ├─ HitlToolCallExecutor     callTools：审批/预执行/结构化/并行/超时/顺序对齐/单工具限额/工具事件
│   ├─ HitlContextInjector      技能/工具/LRU/RAG/结构化工具注入与对应系统消息事件
│   ├─ HitlHistoryCompactor     截断/总结/总结轮装配/历史回收
│   └─ HitlEventEmitter         事件构造、seq、同步分发、异常隔离
├─ store/
│   ├─ HitlAgentSessionStore            会话持久化存储契约（store / load）
│   └─ DefaultHitlAgentSessionStore     默认文件系统实现（StdConst 持久化目录/agent-sessions/{sessionId}/data.json）
├─ tool/  tools/  test/       （既有）
├─ docs/                      模块文档（plan.md / framework.md / quickstart.md / todo.md）
```

原则：`HitlAgent` 保留公共字段与注入点（`@Data`），协作类通过持有 `HitlAgent` 引用或参数调用，避免破坏链式赋值风格。

---

## 3. 事件系统设计

### 3.1 事件对象

```java

@Data
@NoArgsConstructor
public class HitlAgentEvent implements BaseMutator<HitlAgentEvent> {
  protected String type;      // HitlAgentEventType 常量
  protected Object data;      // 载荷，见 §3.3 事件表
  protected long seq;         // 会话内单调递增序号（从 1 开始）
  protected long timestamp;   // 发射时间戳（毫秒）
}
```

### 3.2 分发模型（先简单 Consumer，后续可升级分发器）

- 会话持有 `protected transient List<Consumer<HitlAgentEvent>> eventConsumers`（懒初始化为 `CopyOnWriteArrayList`）。
- 会话提供便捷方法：`onEvent(Consumer<HitlAgentEvent>)`（追加并返回 session
  便于链式）、`offEvent(Consumer<HitlAgentEvent>)`、`fireEvent(HitlAgentEvent)`（可由 `internal.HitlEventEmitter` 调用）。
- 分发方式：**同步、同线程**按注册顺序依次调用；顺序与状态变更严格一致（保证消费者看到的状态等于事件发生时状态）。
- 异常隔离：单个消费者抛异常被捕获丢弃，不影响其他消费者与推理流程；不自动移除故障消费者。
- 事件不落历史、不进入快照字段（`eventConsumers` transient）；需要留痕由消费者自行处理。
- 后续演进：将 `List<Consumer<HitlAgentEvent>>` 抽象为 `HitlAgentEventDispatcher` 接口（注册 / 按 type 过滤 /
  异步队列），当前调用点集中在 `HitlEventEmitter`，替换成本低。

### 3.3 事件类型常量与映射

命名规则：回显类 `echo_` 前缀；控制类 `action_` 前缀；ops 已使用的值原样保留（表内标注“ops 同值”）。

| 常量                         | 值                                | 类别 | 触发时机                                                                                      | data 载荷                                                                                            |
|----------------------------|----------------------------------|----|-------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|
| `ECHO_PROGRESS`            | `echo_progress`（ops 同值）          | 回显 | 驱动阶段变化：准备上下文 / 工具调用中 / 模型推理中 / 推理完成等                                                      | `String` 阶段文本                                                                                      |
| `ECHO_SYSTEM_INJECT`       | `echo_system_inject`（ops 同值）     | 回显 | 系统消息动态注入：技能推荐、主动 RAG、显式 system 注入                                                         | `HitlMessage`（type=system）                                                                         |
| `ECHO_SKILL`               | `echo_skill`（ops 同值）             | 回显 | 技能清单注入 modelReq                                                                           | `HitlMessage`（type=system）                                                                         |
| `ECHO_DYNAMIC_TOOL`        | `echo_dynamic_tool`（ops 同值）      | 回显 | LRU 动态工具 `SYSTEM_PROMPT` 注入                                                               | `HitlMessage`（type=system）                                                                         |
| `ECHO_LRU_TOOLS`           | `echo_lru_tools`（ops 同值）         | 回显 | LRU 裁剪完成，暴露的工具名列表                                                                         | `List<String>`                                                                                     |
| `DEFINITION_TOOL`          | `definition_tool`（ops 同值）        | 回显 | 本轮暴露给模型的一个工具定义（逐个发射）                                                                      | `ToolDefinition`                                                                                   |
| `REQUEST_TOOL`             | `request_tool`（ops 同值）           | 回显 | assistant 消息携带 `tool_calls` 时逐个发射                                                         | `ToolCallRequest`                                                                                  |
| `ECHO_TOOL`                | `echo_tool`（ops 同值）              | 回显 | 一次工具调用结果回填历史时（含拒绝/超时/报错占位结果）                                                              | `HitlMessage`（type=tool，`ToolMessage.request` 含调用信息）                                               |
| `TOOL`                     | `tool`（ops 同值）                   | 回显 | tool 消息进入 `messageList` 时                                                                 | `HitlMessage`（type=tool）                                                                           |
| `ASSISTANT`                | `assistant`（ops 同值）              | 回显 | 模型返回的 assistant 消息进入历史时                                                                   | `HitlMessage`（type=assistant）                                                                      |
| `ECHO_INTERJECT`           | `echo_interject`（ops 同值）         | 回显 | 待投递队列中的消息在安全边界写入历史**之前**（先回显后入列）                                                          | `HitlMessage`（追加的原始消息）                                                                             |
| `ECHO_RECYCLE_MAP`         | `echo_recycle_map`（ops 同值）       | 回显 | 历史回收阶段结束后 `recycleMap` 非空或发生变化                                                            | `Map<String, String>`                                                                              |
| `ECHO_REQUEST_PAYLOAD`     | `echo_request_payload`（ops 同值）   | 回显 | `ctx.enableEchoRequestPayload=true` 时模型调用前                                                | `AiRequest`                                                                                        |
| `ECHO_ERROR`               | `echo_error`（基座新增）               | 回显 | 驱动 / 推理异常                                                                                 | `String`（异常类 + 消息）                                                                                 |
| `ECHO_USAGE`               | `echo_usage`（ops 同值，预留）          | 回显 | 预留：当前 `AiModel`/`AssistantMessage` 无 usage 字段，暂不发射                                        | —                                                                                                  |
| `ACTION_RUN_STATUS`        | `action_run_status`（基座新增）        | 控制 | `runStatus` 变更：running / approval / summary_done / finish / limited / interrupted / error | `String`（新状态值）                                                                                     |
| `ACTION_APPROVAL_REQUIRED` | `action_approval_required`（基座新增） | 控制 | 本轮存在需要审批的调用，会话在 `approval` 暂停                                                             | `Map<String, Object>`：`toolCalls`=List\<ToolCallRequest\>，`approvals`=List\<HitlToolCallApproval\> |
| `ACTION_SUMMARY_DONE`      | `action_summary_done`（基座新增）      | 控制 | 总结轮完成，会话在 `summary_done` 暂停                                                               | `HitlMessage`（type=assistant，总结消息）                                                                 |

说明：

- ops 适配层负责把上述事件翻译成现有前端协议（`OpsSecureReturn` + `attrs.type`），基座不依赖 `i2f-springboot-ops-starter`
  任何类型。
- 工具并行执行时不在工作线程发射事件；统一在 `callTools` 结果回填阶段按“消息最终写入顺序”（默认 align=true
  即调用序）发射 `ECHO_TOOL` / `TOOL`，保证事件顺序与 `messageList` 一致。
- `ECHO_SYSTEM_INJECT`、`ECHO_SKILL`、`ECHO_DYNAMIC_TOOL` 只对注入到 modelReq 的临时系统消息发射，不写入 `messageList`
  （与现状一致）。

---

## 4. 单 Session 数据面设计（HitlAgentSession）

### 4.1 字段定义

| 分类 | 字段                        | 类型                                         | 说明                                                                                                              |
|----|---------------------------|--------------------------------------------|-----------------------------------------------------------------------------------------------------------------|
| 新增 | `sessionId`               | `String`                                   | 会话唯一标识：`createSession` 时以 `UUID.randomUUID().toString().replace("-", "").toLowerCase()` 生成（32 位小写无连字符；持久化存储索引键） |
| 既有 | `messageList`             | `List<HitlMessage>`                        | 全量历史消息（含 tool / assistant / 追加插话）                                                                               |
| 新增 | `historyList`             | `List<HitlMessage>`                        | 历史归档消息列表：保存截断/压缩总结替换时被丢弃的消息（按对象身份去重），保证 `historyList + messageList` 为完整会话历史                                     |
| 既有 | `toolList`                | `List<ToolDefinition>`                     | 本轮暴露给模型的工具快照（不含结构化临时工具）                                                                                         |
| 既有 | `context`                 | `HitlAgentContext`                         | 控制面引用                                                                                                           |
| 既有 | `runStatus`               | `String`                                   | 运行状态，见 §5                                                                                                       |
| 新增 | `errorMessage`            | `String`                                   | `runStatus=error` 时的异常摘要                                                                                        |
| 新增 | `pendingMessageList`      | `List<HitlMessage>`                        | **统一追加/插话待投递队列**（FIFO）                                                                                          |
| 迁入 | `currentInferCount`       | `int`                                      | 推理次数（原 ctx）                                                                                                     |
| 迁入 | `currentToolCallCount`    | `int`                                      | 工具调用次数（原 ctx）                                                                                                   |
| 迁入 | `lruToolNames`            | `List<String>`                             | LRU 工具名（原 ctx）                                                                                                  |
| 迁入 | `recycleMap`              | `Map<String, String>`                      | `ref://` 回收映射（原 ctx）                                                                                            |
| 迁入 | `toolCallApprovalList`    | `List<HitlToolCallApproval>`               | 本轮审批/拒绝表（原 ctx，只活一轮）                                                                                            |
| 迁入 | `toolPreCalledResultList` | `List<HitlToolPreCalledResult>`            | 外部预执行结果（原 ctx，只活一轮）                                                                                             |
| 迁入 | `structureResultTool`     | `ToolRawDefinition`                        | 结构化临时工具（原 ctx）                                                                                                  |
| 迁入 | `structureResult`         | `HitlStructureResult`                      | 结构化结果（原 ctx）                                                                                                    |
| 新增 | `toolCallCountMap`        | `Map<String, Integer>`                     | 单工具调用次数（吸纳旧 AiAgent 限额）                                                                                         |
| 新增 | `toolFailureCountMap`     | `Map<String, Integer>`                     | 单工具同参数失败计数，key=`name##arguments`                                                                                |
| 新增 | `activeAction`            | `String`                                   | 当前运行序列的 action（如 `summary`），控制总结轮独占插话，finish 后清空                                                                |
| 新增 | `running`                 | `boolean`                                  | 单飞运行标记（受监视器保护；声明为 transient 不参与快照）                                                                              |
| 新增 | `eventSeq`                | `long`                                     | 事件序号（随快照保留）                                                                                                     |
| 新增 | `mutex`                   | `transient Object`                         | 单飞监视器（懒创建，不参与序列化）                                                                                               |
| 新增 | `eventConsumers`          | `transient List<Consumer<HitlAgentEvent>>` | 事件消费者列表（懒创建 `CopyOnWriteArrayList`；由 `eventConsumers()` 提供懒初始化访问）                                               |
| 新增 | `pendingMessageActionMap` | `transient Map<HitlMessage, String>`       | 待投递消息对应的 action（`IdentityHashMap`，按消息实例关联，入列时写入、投递时消费；仅运行时，不参与快照）                                               |

约定：

- 所有持久化候选状态均为 POJO / `List` / `Map`，不引入自定义状态图对象；`transient` 字段仅限运行时接线（锁、消费者、running
  标记）。
- 懒初始化：`ensureRuntime(session)` 在 `createSession`
  与每次驱动入口调用，补齐 `pendingMessageList`、`historyList`
  （归一化为 `CopyOnWriteArrayList`）、`lruToolNames`、`recycleMap`（重建为 `ConcurrentHashMap` 并过滤 null
  key/value）、`toolCallCountMap`、`toolFailureCountMap`、`eventConsumers`、`mutex`。
- `last()` / `structureResult()`
  快捷方法保留；新增 `onEvent/offEvent/fireEvent`、`pendingMessages()`、`historyMessages()`/`historyList()` 便捷方法。
- 会话标识：`createSession` 生成 `sessionId`（32 位小写无连字符 UUID，见 `HitlAgentSession.newSessionId()`
  ）；手工构造或旧快照缺失时由 `DefaultHitlAgentSessionStore` 在存储/加载时补齐。
- Lombok `@Data` 对 `mutex` / `eventConsumers` 需加 `@EqualsAndHashCode.Exclude @ToString.Exclude`，避免比较/打印问题。
- 会话载体类名为 `HitlAgentSession`（原 `HitlAgentResponse` 重命名），保持 Lombok `@Data` / `@NoArgsConstructor` 生成访问器，不手写
  getter/setter；默认存储实现使用 `@Getter` 生成访问器。

### 4.2 控制面（HitlAgentContext）收敛后字段

保留：`enableMergeTopSystemMessage`、`enableTools`、`enableParallelToolCalls`、`toolCallMaxWaitTimeoutSeconds`、`enableAlignToolCallResultOrder`
（默认改 `true`）、回收开关与阈值、LRU 开关/数量/推荐、技能开关/推荐、RAG
开关/主动检索、历史截断/总结、`maxInferCount`/`maxToolCallCount`、`enableStructureResult`/`structureResultType`、`toolCallApprovalStrategy`、`custom`。

新增：
| 字段 | 默认 | 说明 |
|----|----|----|
| `enableEchoRequestPayload` | `false` | 是否发射 `ECHO_REQUEST_PAYLOAD`（调试用） |
| `maxSingleToolCallCount` | `20` | 单个工具名调用次数上限（`<=0` 不限制），超限返回工具错误文本占位 |
| `maxSingleToolSameArgumentFailureCount` | `3` | 同工具同参数连续失败次数上限（`<=0`
不限制），达到后直接返回错误占位不再执行 |
| `extraToolList` | `null` | 请求级/服务级附加工具定义（与 `toolManager.listTools()` 合并，同名以 extra 覆盖；为 AiService
迁移预留） |

### 4.3 HitlRequest / RunStatus 扩展

- `HitlRequest` 新增 `protected String action;` 与常量接口 `HitlRequest.Action`：`String summary = "summary";`（总结独占轮；ops
  适配层将 `summary-history` 映射为 `summary`）。
- `HitlAgentSession.RunStatus` 新增 `String running = "running";`
  ；保留 `finish` / `interrupted` / `error` / `approval` / `limited` / `summary_done`。

---

## 5. 驱动模型：统一追加的插话模式

### 5.1 对外 API（HitlAgent）

```java
// 创建 Session（原 prepare；初始化数据面容器；不触发推理）
public HitlAgentSession createSession(HitlRequest request, HitlAgentContext ctx)

// 统一追加入口：消息入待投递队列；空闲则当前线程取得单飞锁同步驱动，运行中则只入队立即返回
public HitlAgentSession append(HitlAgentSession session, HitlRequest append)

// 单条便捷追加
public HitlAgentSession appendMessage(HitlAgentSession session, HitlMessage message)

// 恢复驱动（append=null 的语义）：用于 approval 决策回填后、summary_done 归档后继续跑
public HitlAgentSession resume(HitlAgentSession session)

// 审批回填：写入 session.toolCallApprovalList（reject=true 项保留为拒绝）后自动 resume
public HitlAgentSession resolveApproval(HitlAgentSession session, List<HitlToolCallApproval> approvals)

// 一次性阻塞调用：createSession + append（后端自动化 / 旧 AiService 代理迁移用；无有效消息时不触发推理，仅初始化会话并写入 action）
public HitlAgentSession complete(HitlRequest request, HitlAgentContext ctx)
```

移除旧 `prepare` / `next`；`generate` 下沉为内部驱动循环 `drive(session)`；单轮流水线 `infer`
下沉为内部 `inferRound(session, ...)`（不对外承诺，不承担审批门/循环）。

### 5.2 单飞与队列状态机

会话锁 = `session.mutex()` 监视器 + `session.running` 标记：

```
append(session, req):
  normalize(req) → messages（过滤 null）
  synchronized(mutex):
    ensureRuntime(session)
    pendingMessageList.addAll(messages)
    backupActions(messages)                         // 携带 action 的消息按实例写入 pendingMessageActionMap
    if running: return session                       // 运行中：纯插话入队
    if !messages.isEmpty() && runStatus in {approval, summary_done}: return session
                                                      // 暂停态且携带非空消息：只入队，等待 resolveApproval/resume
                                                      // 空消息（resume）才继续驱动
    running = true                                   // 当前线程成为驱动者
  return drive(session)                              // 在调用线程同步驱动

resume(session) = append(session, null)

drive(session):
  try:
    setStatus(running)                               // 发射 action_run_status(running)
    while (true):
      runGenerateLoop(session)                       // 内部 ReAct 循环，直到出现对外暂停/结束状态
      synchronized(mutex):
        if runStatus in {approval, summary_done, limited, interrupted, error}:
          running = false; return session             // 暂停/终止：等待外部决策或新输入
        // runStatus == finish
        if pendingMessageList.isEmpty():
          running = false; return session
        // 结束瞬间有插话入队：继续下一轮驱动（循环）
  catch (Throwable e):
    session.errorMessage = ...
    session.runStatus = error
    emit(ECHO_ERROR, ...)
    emit(ACTION_RUN_STATUS, error)
  finally:
    synchronized(mutex): running = false
```

关键语义：

- **无丢失唤醒**：入队与 `running` 判定在同一个 `synchronized(mutex)`
  内完成；驱动者在判定退出前同样在锁内检查 `pendingMessageList`，避免“刚判空就入队但拿不到锁”的窗口。
- **暂停态不自动续跑**：`approval`（等待审批）、`summary_done`（等待归档/继续）期间 `append`
  只入队不驱动；必须由 `resolveApproval` / `resume` 显式触发。其余状态（`finish` / `limited` / `interrupted` / `error`
  ）再次 `append` 即开启新驱动序列。
- **同步阻塞边界**：空闲时调用 `append` 的线程同步执行直到下一暂停点或 `finish`；因此后端自动化直接 `complete()`
  即可阻塞拿到结果；前端 SSE 适配层把 `append` 放在工作线程执行并同步消费事件流。
- 旧 `if (Thread.currentThread().isInterrupted())` 中断检查保留在 `runGenerateLoop`；中断退出状态 `interrupted`。

### 5.3 安全边界与待投递消息消费

`isInterjectSafeBoundary(messageList)`：

- 取最后一条**标准类型**消息（跳过 `summary` 等非标准消息）；
- 若为 `assistant` 且 `toolCallRequestList` 非空 → **不安全**（等待工具结果，保证 `assistant(tool_calls)`
  后紧跟同序 `tool` 消息）；
- 其余情况（user / system / tool / 无 tool_calls 的 assistant / 空列表）→ 安全。

`drainPendingMessages(session, targetList)`：

1. `pendingMessageList` 为空 → 返回；
2. 若处于总结独占轮（`activeAction == summary` 或当前消息列表含 `summary` 类型消息）→ **不投递**，保留队列等待；
3. 若 `!isInterjectSafeBoundary(session.messageList)` → 不投递，等待下一安全边界；
4. 取出队列全部消息（FIFO，一次取完）并清空队列；
5. 对每条消息：**先发射 `ECHO_INTERJECT`**（data=原始 `HitlMessage`），再写入 `session.messageList` 与当前 `targetList`；
6. 若本条携带 action（由 `append` 时传入的 `HitlRequest.action` 决定）：非空则写入 `session.activeAction`。

消费时机（每轮 `inferRound` 内两处）：

- **轮次开始**：若当前安全边界成立，先消费队列再进行技能/工具/RAG 推荐与消息构建（保证首轮追加的用户消息能参与推荐与上下文计算）；
- **工具执行之后**：若本轮 `callTools` 追加了工具结果（此时完成配对、安全边界成立），在 `recycleToolMessage`
  之后、`mergeTopSystemMessage` / 模型调用之前消费队列（对应 ops 的“工具结果成对完整后投递插话”）。

总结轮独占：

- 自动总结：`truncateOrCompressMessageList` 插入 `summary` 消息后，只要 `messageList` 中仍存在 `summary`
  类型消息，`drainPendingMessages` 均跳过；
- 显式 action：`HitlRequest.Action.summary` 设置 `session.activeAction=summary`
  ，该运行序列（含其后工具续跑轮）不投递插话；在被总结消息重新装配（`resolvedSummaryResult`）并最终 `finish`
  后清空 `activeAction`。

### 5.4 审批 / 总结 / 结构化恢复契约

| 场景    | 暂停状态                      | 控制事件                                                                | 外部动作              | 恢复方式                                                                                                                  |
|-------|---------------------------|---------------------------------------------------------------------|-------------------|-----------------------------------------------------------------------------------------------------------------------|
| 工具审批  | `approval`                | `action_approval_required`（toolCalls + 预置审批表） + `action_run_status` | 决定批准/拒绝           | `resolveApproval(session, approvals)`（拒绝项 `reject=true`，其余放行；空列表=全部批准）或直接设置 `session.toolCallApprovalList` 后 `resume` |
| 会话总结  | `summary_done`            | `action_summary_done`（总结 assistant 消息） + `action_run_status`        | 归档/打印压缩结果         | `resume(session)`（内部走 `resolvedSummaryResult` 装配并继续）                                                                  |
| 结构化输出 | 不暂停                       | —                                                                   | —                 | 内部自我续跑，最终从 `session.structureResult()` 取值                                                                             |
| 异常    | `error`                   | `echo_error` + `action_run_status(error)`                           | 读取 `errorMessage` | 新输入重新 `append`                                                                                                        |
| 限额/中断 | `limited` / `interrupted` | `action_run_status`                                                 | —                 | 新输入重新 `append`                                                                                                        |

审批表 / 预执行表只活一轮的既有语义保留：`inferRound` 末尾清空 `toolCallApprovalList` / `toolPreCalledResultList`。
`action_approval_required` 的 `approvals` 为预置表（需审批项 `reject=true`、无需审批项 `reject=false`
），外部只需回填拒绝项（或通过 `resolveApproval` 统一写入）。

### 5.5 单工具限额与失败熔断（吸纳旧 AiAgent）

在 `HitlToolCallExecutor` 的每个调用任务内：

1. 执行前先查 `toolFailureCountMap[name##arguments]`，达到 `maxSingleToolSameArgumentFailureCount`
   时直接返回占位错误文本 `error, tool [name] call failure count exceed limit count, please check arguments.`；
2. 执行前递增 `toolCallCountMap[name]`，超过 `maxSingleToolCallCount`
   时返回占位错误文本 `error, tool [name] call count exceed limit count.`；
3. 执行抛异常时 `toolFailureCountMap[name##arguments]` +1；
4. 与既有全局 `maxToolCallCount` / `maxInferCount` 并存；占位结果同样生成 `ToolMessage` 保证配对，并走正常的事件发射与顺序回填。

### 5.6 旧 AiService 重构对接预埋（本轮仅基座侧）

为后续重写 `AiServiceDynamicProxyHandler`（声明式过程调用）预留：

- `HitlAgent.complete(request, ctx)`：一次性阻塞调用，等价 createSession + append（代理可直接调用）；
- `HitlAgentContext.extraToolList`：请求级工具定义注入（`@AiTools` 声明的 bean / 类 /
  自省工具由代理解析后放入），与 `toolManager` 工具合并；
- `HitlAgentContext.enableSkills` + `skillsTools` 可做方法级技能开关；
- 结构化返回：`ctx.enableStructureResult=true` + `structureResultType=方法返回类型`
  ，完成后从 `session.structureResult().getData()` 取结果，代理侧再反序列化/转换（替代旧版从 assistant 文本反序列化）；
- system/user 提示词模板与参数拼装、返回类型分派（`HitlAgentSession` / `HitlMessage` / `CharSequence` /
  结构化类型）属于代理适配层逻辑，本轮不迁移。

明确不做：标签过滤链（`Predicate<Set<String>>` 过滤工具/技能）、工具拦截器（`IProxyInvocationHandler`
）、中断开关（`AtomicBoolean interrupt`）；MCP 工具统一走 `ToolManager` 抽象。

---

## 6. 单轮流水线与事件发射点

`inferRound(session, ...)` 顺序（序号即执行序，★ 为事件点）：

```
1)  ensureRuntime(session) + ctx.recycleMap 归一化（重建 ConcurrentHashMap 并过滤空值）
2)  注入 ToolCallContextHolder：request / ctx / session(替代原 resp) / modelReq
3)  轮首安全边界检查：drainPendingMessages(session, ...)          ★ ECHO_INTERJECT（先回显后入列）
4)  消息转换（HitlMessage → AiMessage，跳过 toAiMessage() 为 null 的项）
5)  技能：enableSkills && enableTools && skillsTools != null 时
      a. recommendSkills()：建 embedding 检索前判空 ragWorker/model（P1-14）
         命中时 add(0, SystemMessage)                            ★ ECHO_SYSTEM_INJECT
      b. 技能清单：convertSkillDefinitionsAsSystemPrompt → add(0, ...)
                                                                  ★ ECHO_SKILL
6)  工具：enableTools 时
      a. 合并 toolManager.listTools() + ctx.extraToolList（同名 extra 覆盖）
      b. filterTools()：LRU 保留/推荐/淘汰 + 框架固定工具（LinkedHashSet 去重）
      c. 逐个发射暴露工具定义                                  ★ DEFINITION_TOOL × N
      d. enableLruTools 时 SYSTEM_PROMPT add(0, ...)           ★ ECHO_DYNAMIC_TOOL
      e. filterTools 后发射保留的工具名（LRU 开关开启时）             ★ ECHO_LRU_TOOLS
7)  主动 RAG：enableRags && enablePositiveRag && ragWorker != null
      && 最后一条 std 消息为 user 时检索（P1-11）
      → 结果以 SystemMessage 注入（不再用 UserMessage 追加尾部）        ★ ECHO_SYSTEM_INJECT
8)  callTools()：执行历史末条 assistant(tool_calls)
      - 幂等跳过已执行 id / 审批表判定 / 外部预执行结果 / 结构化临时工具
      - 内部工具执行（并行池 enabled 时提交，CallerRuns、超时占位、单工具限额）
      - 结果按对齐开关回填（默认 align=true 按调用序；先清理预置同 id tool 消息）
                                                                  ★ ECHO_TOOL + TOOL（按回填顺序逐个）
      - 更新 lruToolNames（含动态加载工具）
9)  recycleToolMessage()（使用 session.recycleMap；保留计数在 session）
                                                                  ★ ECHO_RECYCLE_MAP（map 非空或变化时）
10) 工具执行后安全边界检查：drainPendingMessages(session, modelReq)  ★ ECHO_INTERJECT（在 recycle 之后、merge/模型调用之前）
11) mergeTopSystemMessage()（enableMergeTopSystemMessage 时合并置顶，包裹 <system_scope>）
12) session.toolList ← modelReq.toolList 快照（不含结构化临时工具）
13) 结构化：session.structureResultTool != null 时追加到 modelReq.toolList
14) ctx.enableEchoRequestPayload 时                              ★ ECHO_REQUEST_PAYLOAD
15) 阶段进度                                                   ★ ECHO_PROGRESS（工具调用中/模型推理中/完成）
16) model.generate(modelReq)
      → assistant 追加进 session.messageList                     ★ ASSISTANT
      → 含 tool_calls 时逐个发射                               ★ REQUEST_TOOL × N
17) 清空 session.toolCallApprovalList / toolPreCalledResultList（保留计数/recycleMap/lruToolNames/structureResult）
```

`runGenerateLoop(session)`（原 `generate` 循环）在每轮 `inferRound` 之后：

- 中断 / 推理上限 / 工具上限 → 置 `limited` / `interrupted` 退出；
- `resolvedSummaryResult` 命中 → 置 `summary_done` 退出（发射 `action_summary_done`）；
- `truncateOrCompressMessageList` 命中 → 内部 continue（不改变对外状态，不再用 null 瞬时状态重建）；
- 审批判定 `onToolCallsApproval` 命中 → 置 `approval` 退出（发射 `action_approval_required`）；
- 无 tool_calls 的 assistant → 若 `handleStructureResult` 命中则注入指令内部 continue；否则置 `finish` 退出；
- 所有对外状态变更处统一：设置 `session.runStatus` → `action_approval_required/action_summary_done`
  （如有）→ `action_run_status`。

事件顺序约定：同一轮内，先 `ECHO_INTERJECT`（入列前），再模型请求相关（`ECHO_REQUEST_PAYLOAD`），再 `ASSISTANT` / `REQUEST_TOOL`
；下一轮工具执行回填时再发 `ECHO_TOOL` / `TOOL`；状态事件在退出暂停点/结束时发。

---

## 7. 实施路线

### 阶段 A：数据面与事件地基

- 新增 `event/HitlAgentEvent`、`event/HitlAgentEventType`；`HitlAgentSession`
  增加运行态字段与 `onEvent/offEvent/fireEvent`；`HitlAgentContext` 精简（迁出运行态）+
  新增配置字段；`HitlRequest.action`；`RunStatus.running`。
- `internal/HitlEventEmitter`：seq 递增、时间戳、同步分发、消费者异常隔离。

### 阶段 B：会话驱动（统一追加模式）

- `HitlAgent.createSession/append/appendMessage/resume/resolveApproval/complete`；移除 `prepare/next`；`drive`
  单飞循环（监视器 + running 标志 + 无丢失唤醒检查）；`pendingMessageList` 队列 + 安全边界判定 + 全量 FIFO 投递 +
  总结轮独占；暂停态只入队。
- 原 `infer`/`generate` 重构为 `inferRound` + `runGenerateLoop`，全部读写改为 session 数据面。

### 阶段 C：模块拆分与事件埋点

- 拆分 `internal/HitlToolCallExecutor`、`internal/HitlContextInjector`、`internal/HitlHistoryCompactor`，控制单文件/单方法体量。
- 按 §6 埋点发射全部事件（含工具顺序对齐、单工具限额/失败熔断 §5.5、审批/总结/错误事件）。
- 审批暂停/恢复、总结暂停/恢复、结构化续跑、`RunStatus.error` 捕获与 `errorMessage`。
- `HitlAgent` 中常量 `HOLDER_KEY_RESP` 调整为 `HOLDER_KEY_SESSION`（语义由 session 替代，`ToolCallContextHolder` 类本身不改）。

### 阶段 D：缺陷收口

- P0-4（align 默认 true）、P1-9、P1-11、P1-12（文档）、P1-13（Javadoc + error）、P1-14、P2-1、P2-2、P2-3。

### 阶段 E：Demo 与基础验证

- 更新 `test/TestAgent.java.demo` 为新 API（`createSession` + `append` + 事件控制台回显 + `resolveApproval`/`resume`
  ），保持手工可运行；
- 完成单模块编译校验（如 `mvn -pl i2f-jdk/i2f-ai-std -am -DskipTests compile`）；
- 单元测试按 D10 暂缓，编码收尾后按 §11 补充。

### 后续（本轮不做，记录备查）

- ops 适配层（`i2f-springboot-ops-starter`）：事件 → SSE/`ECHO_*` 翻译、`HitlOpenAiAdapter`、前端协议兼容、双轨灰度；
- `AiServiceDynamicProxyHandler` 按新基座重写迁移；
- 流式（`AiStreamModel` 探测）、多模态逃生舱、工具特殊返回类型扩展点、异步任务扩展点；
- 前端维持 / 后端维持双通道适配（基座已提供 `HitlAgentSessionStore` + `DefaultHitlAgentSessionStore` 文件持久化，见 §9）。

---

## 8. 回归不变式（迁到服务端后必须守住）

1. `assistant(tool_calls)` 后必须紧跟**同序**的 tool 消息；`enableAlignToolCallResultOrder` 默认 `true`。
2. 插话只在安全边界插入；总结独占轮（`summary` 消息存在或 `activeAction=summary`）不投递插话。
3. 待投递消息**先回显（`ECHO_INTERJECT`）后写入历史**。
4. 同一 Session 任意时刻只有一个驱动循环在跑（单飞：`running` + `mutex`）。
5. 暂停态（approval / summary_done）下 `append` 不自动续跑，只入队。
6. 审批表/预执行表只活一轮；`approval` 出口预置全量条目，外部只回填拒绝项。
7. 系统消息注入使用 `add(0, ...)`，后插入的在更前面；稳定内容优先靠前以命中 KvCache。
8. 已在历史末尾的已执行 `tool_call_id` 幂等跳过，不得重复执行。
9. 任何异常不得破坏 assistant/tool 配对：工具执行异常/超时/限额/拒绝均生成 `ToolMessage` 占位。

---

## 9. 会话持久化（已实现）

- 会话标识：`HitlAgentSession.sessionId` 在 `createSession`
  创建时生成，格式为 `UUID.randomUUID().toString().replace("-", "").toLowerCase()`
  （32 位小写无连字符）；缺失时由默认存储在 `store` / `load` 时补齐。
- 存储契约 `i2f.ai.std.agent.hitl.store.HitlAgentSessionStore`：
    - `void store(HitlAgentSession session)`：将 `HitlAgentSession` JSON 序列化保存；
    - `HitlAgentSession load(String sessionId)`：按 `sessionId` JSON 反序列化恢复，不存在返回 `null`。
- 默认文件系统实现 `i2f.ai.std.agent.hitl.store.DefaultHitlAgentSessionStore`：
    - 默认根目录：`StdConst.RUNTIME_PERSIST_DIR + "/agent-sessions"`；
    - 会话文件：`{根目录}/{sessionId}/data.json`（UTF-8 JSON，覆盖写入，写前创建目录）；
    - 支持注入自定义根目录（`File`）与 `IJsonSerializer`；`sessionId` 仅允许 `[A-Za-z0-9_-]`（防路径穿越）；
    - IO / 反序列化异常包装为 `IllegalStateException`（含 `sessionId` 与文件路径），文件不存在 `load` 返回 `null`。
- 可持久化内容：`HitlAgentSession` 全部非 transient 字段（`sessionId`、`messageList`、`historyList`、`toolList`
  快照、`context`
  基础配置、运行态计数/映射/结果、待投递队列等）。
- 不随快照恢复：
    - transient 运行时接线（`running` / `mutex` / `eventConsumers` / `pendingMessageActionMap`）；
    - `ToolRawDefinition` 绑定字段（`bindMethod` / `bindClass` / `bindTarget`）；
    - 接口 / Class 类型字段（`toolCallApprovalStrategy`、`extraToolList`、`structureResultType`、`custom` 等）无法从 JSON
      多态还原，恢复后需使用方重新注入；`toolList` 为接口列表快照，恢复后可为空，下一轮推理重新填充。
- 恢复后直接调用 `append` / `resume` / `resolveApproval` 即可继续驱动：`ensureRuntime` 归一化集合/映射容器并懒创建运行时接线；
  事件消费者需重新 `onEvent` 注册。
- 自定义存储：使用方按自己的方案（数据库 / Redis / 对象存储等）实现 `HitlAgentSessionStore` 即可接入持久化与恢复。

---

## 10. 影响文件清单

| 动作    | 文件                                                                                                                     |
|-------|------------------------------------------------------------------------------------------------------------------------|
| 修改    | `i2f-jdk/i2f-ai-std/src/main/java/i2f/ai/std/agent/hitl/HitlAgent.java`                                                |
| 修改    | `.../hitl/HitlAgentContext.java`                                                                                       |
| 重命名   | `.../hitl/HitlAgentSession.java`（原 `HitlAgentResponse.java`）                                                           |
| 修改    | `.../hitl/HitlRequest.java`                                                                                            |
| 新增    | `.../hitl/store/HitlAgentSessionStore.java`                                                                            |
| 新增    | `.../hitl/store/DefaultHitlAgentSessionStore.java`                                                                     |
| 新增    | `.../hitl/event/HitlAgentEvent.java`                                                                                   |
| 新增    | `.../hitl/event/HitlAgentEventType.java`                                                                               |
| 新增    | `.../hitl/internal/HitlEventEmitter.java`                                                                              |
| 新增    | `.../hitl/internal/HitlToolCallExecutor.java`                                                                          |
| 新增    | `.../hitl/internal/HitlContextInjector.java`                                                                           |
| 新增    | `.../hitl/internal/HitlHistoryCompactor.java`                                                                          |
| 修改    | `.../hitl/tools/RecycleTools.java`（回收映射改为从 `ToolCallContextHolder` 中 `HOLDER_KEY_SESSION` 取 `session.getRecycleMap()`） |
| 修改    | `.../hitl/test/TestAgent.java.demo`                                                                                    |
| 新增    | `i2f-tools/i2f-tools-hitl-test/`（独立测试工程，fat 依赖本地 install 包，非默认 module；用法与回归入口见 §13）                                    |
| 新增/移动 | `.../hitl/docs/`：`plan.md`、`framework.md`、`quickstart.md`、`todo.md`                                                    |

不改动：`tool/*`、`i2f-springboot-ops-starter` 任何文件；`tools/*` 仅 `RecycleTools.java` 随回收映射迁移到 session
数据面而调整（`RagEmbeddingCache` 仅调整注入方式，类本身可不动）。

---

## 11. 测试计划（暂缓执行，编码完成后补）

> 本节为无网络依赖的单元测试计划（按 D10 暂缓）；需要真实模型冒烟/集成回归时，直接使用 §13 独立测试工程。

使用假 `AiModel` + 假 `ToolManager`（无网络依赖）：

1. `createSession` 初始化与空 ctx 兜底；`action` 字段传入；
2. `append` 空闲同步驱动 vs 运行中入队（并发线程模拟单飞，验证无丢失唤醒、无重复驱动）；
3. 安全边界：`assistant(tool_calls)` 未配对时插话不投递；工具结果回填后队列全量 FIFO 投递，`ECHO_INTERJECT` 先于历史写入；
4. 总结轮独占：`summary` 消息存在 / `activeAction=summary` 时插话不投递；`summary_done` 后 `resume` 恢复并清空锁定；
5. 审批：`approval` 暂停 → `action_approval_required` 载荷完整 → `resolveApproval` 拒绝项生效 → `resume` 继续；驳回/超时/异常均生成
   tool 占位；
6. 单工具限额与同参数失败熔断占位结果；
7. 并行工具结果顺序（align=true 默认）、工具事件顺序与消息顺序一致；
8. 事件：seq 递增、消费者异常隔离、事件顺序与状态一致；
9. 结构化输出：内部续跑直到取到 `structureResult`；`enableStructureResult=false` 行为；
10. `RunStatus.error`：模型抛异常 → `echo_error` + `action_run_status(error)` + `errorMessage`；
11. `extraToolList` 合并与同名覆盖；
12. 历史：`trimHeadUnpairedToolCalls` 边界（P1-9）、主动 RAG 前置 SystemMessage（P1-11）、`recommendSkills` 无 ragWorker 不
    NPE（P1-14）、`ref://` 回收映射与 `ECHO_RECYCLE_MAP`。

---

## 12. 验收检查项（编码完成时逐条核对）

- [x] `prepare/next` 已移除，`createSession/append/resume/resolveApproval/complete` 语义与 §5 一致
- [x] 运行时状态全部在 `HitlAgentSession`，`HitlAgentContext` 仅控制面配置
- [x] 事件类型命名符合 D3（`echo_` / `action_`，ops 已有值保留），发射点覆盖 §6
- [x] 单飞、无丢失唤醒、暂停态只入队、安全边界全量 FIFO 投递、总结轮独占均实现
- [x] 工具事件与消息顺序一致（align 默认 true）
- [x] 审批 / 总结 / 结构化 / error 恢复契约与 Javadoc 完整
- [x] P0-4 / P1-9 / P1-11 / P1-12 / P1-13 / P1-14 / P2-1 / P2-2 / P2-3 全部收口
- [x] 单文件 ≤1000 行、单方法 ≤100 行（按 §2.2 拆分；`HitlHistoryCompactor.truncateOrCompressMessageList` 已拆出辅助方法）
- [x] `TestAgent.java.demo` 已迁移到新 API（`.demo` 后缀不参与 Maven 编译，且其依赖超出 `i2f-ai-std`
  边界；可编译版本由独立测试工程 `i2f-tools/i2f-tools-hitl-test` 的 `TestAgent.java` 承载并已编译通过）
- [x] 无 ops 依赖（`i2f-ai-std` 不引入 `i2f-springboot-ops-starter`）
- [x] 依赖边界：jdk 模块仅依赖 JDK 与现有 jdk 模块，不引入三方依赖；未改动 `pom.xml`
- [x] 独立测试工程 `i2f-tools/i2f-tools-hitl-test` 编译打包通过，并基于真实模型完成 `chat` / `structure` 冒烟验证
- [x] 附加修复：`HitlHistoryCompactor.truncateHistory` 替换消息回插循环 off-by-one（`i > 0` → `i >= 0`）
- [x] 边界修复：`complete` 无有效消息时不触发推理并保留 `action`
  ；审批拒绝返回拒绝占位且不计入同参数失败熔断；工具任务异常生成错误占位（不再被误判为超时）；`drive`
  异常出口状态迁移与 `running` 复位同锁完成；单轮审批表/预执行表改为 `clear()` 清空
- [x] 历史归档：`HitlAgentSession.historyList` 在截断/压缩总结及总结重组替换 `messageList` 时，通过 `HitlMessage.copy()`
  （委托内部 `AiMessage.copy()`
  ，各消息实现类各自深拷贝）仅归档被丢弃的消息（按对象身份判定保留项避免重复），保证 `historyList + messageList`
  为完整会话历史；`ensureRuntime` 归一化 `historyList` 为 `CopyOnWriteArrayList`
- [x] Session 持久化：`HitlAgentSession` 新增 `sessionId`
  字段及 `newSessionId()`（`UUID.randomUUID().toString().replace("-", "").toLowerCase()`），
  `createSession` 创建时赋值；新增 `HitlAgentSessionStore` 接口（`store(HitlAgentSession)` / `load(String sessionId)`）
  与 `DefaultHitlAgentSessionStore` 文件系统实现（默认路径
  `StdConst.RUNTIME_PERSIST_DIR/agent-sessions/{sessionId}/data.json`，UTF-8 JSON 序列化/反序列化，`sessionId`
  白名单校验防路径穿越，写前建目录，缺失文件 `load` 返回 `null`）；本地脚本验证 JSON 往返（消息/工具调用/历史归档/计数/映射）、
  默认路径生成与非法 `sessionId` 拦截均通过
- [x] 正式化调整：`HitlAgentResponse` 已重命名为 `HitlAgentSession`
  ，文档统一迁至 `.../hitl/docs/`；`DefaultHitlAgentSessionStore` 使用 Lombok `@Getter` 移除手写 getter
- [ ] 单元测试（按 D10 暂缓，见 §11，编码收尾后补充）

---

## 13. 独立测试工程与回归测试入口（i2f-tools/i2f-tools-hitl-test）

### 13.1 定位与边界

- 目录：`i2f-tools/i2f-tools-hitl-test/`，**不纳入** `i2f-tools/pom.xml` 的默认 `modules`，不影响根工程常规构建。
- 用途：验证 `i2f-ai-std` 中 `i2f.ai.std.agent.hitl` 的编译与真实模型运行效果，作为修改 `hitl` 包后的快速冒烟 / 集成回归入口。
- 依赖方式：通过 `<classifier>fat</classifier>` 依赖根工程已 `install` 到本地仓库（`C:\home\maven\mvn`）的胖包，避免与 jdk
  模块的依赖边界冲突：
    - `i2f-ai-std`（被测模块）
    - `i2f-ai-rest-openai`（`HttpOpenAiAiModel` / `HttpOpenAiRagEmbeddingModel`）
    - `i2f-environment-impl`（`SystemAdditionalEnvironment`）
    - `i2f-form`（`DialogBoxes`，交互版 `TestAgent` 使用）
    - `i2f-springboot-ops-starter`（`CommandTools` / `DatetimeTools` / `LocalFileTools`）
- 源码说明：
  - `HitlSmokeTest`：脚本化冒烟入口（`chat` / `structure` / `persist`），逐条打印事件与最终结果；`persist` 固定
    `sessionId=fixed-session-structure-001`，结构化完成后写入默认存储并加载校验；
    - `TestAgent`：自 `i2f-ai-std` 的 `TestAgent.java.demo` 迁移的交互演示；
    - `HitlTestLog`：标准输出/标准错误双写、按日分片日志文件、事件标准输出统一格式与敏感字段脱敏；
    - `DateVo`：结构化输出示例模型。

### 13.2 回归执行步骤（JDK 8 + 离线 Maven）

1. 前置环境变量（需提前在系统中配置，供真实模型/embedding 调用）：

- `DASHSCOPE_OPENAI_URL`
- `DASHSCOPE_API_KEY`

2. 修改 `i2f-ai-std` 后，先在仓库根目录重新 `install` 被依赖模块（含 fat 附件）到本地仓库：

```powershell
$env:JAVA_HOME="C:\Java\jdk1.8.0_201"
$env:Path="C:\Java\jdk1.8.0_201\bin;"+$env:Path
& 'C:\home\maven\apache-maven-3.6.3\bin\mvn.cmd' -o -pl i2f-jdk/i2f-ai-std,i2f-jdk/i2f-ai-rest-openai,i2f-jdk/i2f-environment-impl,i2f-jdk/i2f-form,i2f-springboot/i2f-springboot-ops-starter -am -DskipTests install
```

3. 编译/打包测试工程（生成可执行胖包 `i2f-tools/i2f-tools-hitl-test/target/i2f-tools-hitl-test.jar`
   ，主类 `HitlSmokeTest`）：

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

# 原始交互演示（控制台/弹窗，按需手工执行）
java "-Dfile.encoding=UTF-8" -cp i2f-tools\i2f-tools-hitl-test\target\classes;<fat jars> i2f.ai.std.agent.hitl.test.TestAgent
```

### 13.3 运行日志与事件跟踪

测试工程启动时通过 `HitlTestLog` 将标准输出/标准错误同时双写到控制台与日志文件；事件系统通过 `HitlTestLog.event(event)`
输出，完整保留事件载荷（不截断）：

- 目录：`StdConst.RUNTIME_TMP_DIR` 即 `runtime/tmp`（相对当前工作目录）下的 `hitl-test/`；
- 按日分片文件：`runtime/tmp/hitl-test/hitl-test-yyyy-MM-dd.log`；
- 编码 UTF-8，同一天多次运行追加写入，每次运行以 `========== HitlTest run start/end [...] mode=... ==========` 分隔；
- 事件行格式：`[event#序号][HH:mm:ss.SSS] 事件类型 => 事件载荷`，便于按日期直接 grep 跟踪事件序列；
- 事件载荷中的 `apiKey` / `secret` / `password` / `token` 等敏感字段在输出前脱敏为 `***`。

回归检查参考：

- 进程正常退出（退出码 0），日志文件新增本次运行的 start/end 分隔段；
- `chat`：首轮 `runStatus=finish`，触发 `get_current_datetime` 工具调用并回填，随后第二轮对话同样 `finish`；事件序列包含
  `echo_interject → definition_tool → echo_dynamic_tool → echo_lru_tools → echo_progress → assistant → request_tool → echo_progress → echo_tool → tool → ... → action_run_status(finish)`；
- `structure`：`structureResult`
  输出 `{"data":{"year":...,"month":...,"day":...,"hour":...,"min":...,"sec":...},"success":true,"message":null}` 形态；
- `persist`：固定 `sessionId=fixed-session-structure-001`，结构化完成后写入
  `runtime/persist/agent-sessions/{sessionId}/data.json`
  ；加载后 `sessionId` / `runStatus` / `messageList` / `historyList` /
  `structureResult` / 末条消息内容与保存前一致；恢复后重新注入审批策略并追加「回复：收到」可继续运行至 `finish`，
  再次保存/加载一致，输出 `persist regression PASS`（接口/Class 类型控制面字段无法由 JSON 还原，由使用方重新注入）；
- 日志中不应出现明文密钥（如 `sk-` 前缀），仅保留脱敏后的 `***`。

### 13.4 已执行验证记录（2026-12-14）

- 依赖 `install`（`mvn -o -pl ... -am -DskipTests install`）与测试工程 `package` 均 BUILD SUCCESS；
- `chat`（21:47:16）：退出码 0，两轮对话均 `runStatus=finish`；工具 `get_current_datetime` 自动执行并回填；`echo_lru_tools`
  发射完整暴露工具名列表；事件顺序符合预期；
- `structure`（21:47:28）：退出码 0，`runStatus=finish`，模型调用 `result_store_*` 临时工具，最终 `structureResult` 输出
  `{"data":{"year":2026,"month":12,"day":14,"hour":21,"min":47,"sec":36},"success":true,"message":null}`；
- 日志文件生成于 `runtime/tmp/hitl-test/hitl-test-2026-12-14.log`（UTF-8，追加写入，本次新增 `mode=chat` / `mode=structure`
  两段 start/end 分隔），中文正常、事件载荷脱敏生效（明文密钥匹配数为 0）；
- 更详细说明见 `i2f-tools/i2f-tools-hitl-test/readme.md`；
- 后续边界修复（`complete` 无有效消息/`action`、审批拒绝不计熔断、工具任务异常占位、`drive` error
  路径唤醒窗口、审批/预执行表 `clear()`
  ）完成后已重新执行单模块编译校验（`mvn -o -pl i2f-jdk/i2f-ai-std -am -DskipTests compile` BUILD SUCCESS）；上述 21:47
  冒烟记录为边界修复前构建产物。
- 边界修复后真实模型回归（22:03~22:04）：按 §13.2 重新 `install`（22:03:38 BUILD SUCCESS，01:09 min）与测试工程 `package`（22:
  03:56 BUILD SUCCESS）；
    - `chat`（22:03:59.812 ~ 22:04:08.433）：退出码 0，首轮触发 `get_current_datetime`
      并回填，两轮对话均 `runStatus=finish`、`lastType=assistant`
      ；事件序列 `echo_interject → definition_tool → echo_dynamic_tool → echo_lru_tools → echo_progress → assistant → request_tool → echo_progress → echo_tool → tool → ... → action_run_status(finish)`
      符合预期；
    - `structure`（22:04:11.394 ~ 22:04:22.335）：退出码 0，`runStatus=finish`，模型调用 `result_store_*`
      临时工具，最终 `structureResult`
      输出 `{"data":{"year":2026,"month":12,"day":14,"hour":22,"min":4,"sec":19},"success":true,"message":null}`；
    - 同一日志文件追加新增 `mode=chat` / `mode=structure` 两段 start/end，中文正常，明文密钥匹配数为 0。
- 正式化调整后回归（22:49~22:50）：按 §13.2 重新 `install`（22:49:22 BUILD SUCCESS，01:09 min）与测试工程 `package`（22:49:52
  BUILD SUCCESS）；
  - `persist`（22:49:55.314 ~ 22:50:05.751）：退出码 0，固定 `sessionId=fixed-session-structure-001`；结构化结果
    `{"data":{"year":2026,"month":12,"day":14,"hour":22,"min":50,"sec":2},"success":true,"message":null}`；
    保存到 `runtime/persist/agent-sessions/fixed-session-structure-001/data.json`
    后加载，`messageCount=9`、`historyCount=0`、
    `structureResult` 与原始一致；重新注入审批策略后追加「回复：收到」续跑至 `finish`（`messageCount=11`），
    再次保存/加载一致，输出 `persist regression PASS`；
  - `chat`（22:50:11.578 ~ 22:50:21.807）：退出码 0，两轮均 `runStatus=finish`、`lastType=assistant`；
  - `structure`（22:50:22.142 ~ 22:50:32.855）：退出码 0，`runStatus=finish`，`structureResult` 输出
    `{"data":{"year":2026,"month":12,"day":14,"hour":22,"min":50,"sec":30},"success":true,"message":null}`；
  - 同一日志文件追加新增 `mode=persist` / `mode=chat` / `mode=structure` 三段 start/end，明文密钥匹配数为 0。
