# 02 框架结构概览

> 所在模块:`i2f-jdk/i2f-ai-std`,包路径:`i2f.ai.std.agent`
> 依赖边界:仅使用 JDK 与 `i2f-jdk` 模块内既有能力,不依赖 SpringBoot,不引入三方依赖。
> 关联文档:[01-architecture](01-architecture.md)(设计思想)、[03-quickstart](03-quickstart.md)(
> 快速上手)、[04-plugins](04-plugins.md)(插件机制)

## 1. 四层结构

```mermaid
flowchart TD
    A["HitlAgent<br/>(无状态引擎 / 对外门面)"]
    A1["对外 API<br/>createSession / append / resume /<br/>resolveApproval / complete"]
    A2["插件编程式入口<br/>plugins / addPlugin / resolvePipeline 等"]
    A3["内部驱动<br/>drive / runGenerateLoop / inferRound"]
    R["HitlRuntimeContext<br/>(运行期依赖)<br/>Default / Context / Delegating 实现"]
    C["HitlAgentContext<br/>(控制面:配置 / 开关 / 策略 / 限额)"]
    S["HitlAgentSession<br/>(单会话数据面:历史 /<br/>待投递队列 / 运行态 / 事件接线)"]

    A --> A1
    A --> A2
    A --> A3
    A -->|"resolveRuntime(session)"| R
    A -->|"createSession(request, ctx)"| S
    A -->|"append / resume / resolveApproval 驱动"| S
    S -->|"session.runtimeContext 可覆盖"| R
    C -->|"会话创建时注入"| S
```

## 2. 核心类与包结构

### agent 顶层包

| 类                     | 职责                                                                                                                                 |
|-----------------------|------------------------------------------------------------------------------------------------------------------------------------|
| `HitlAgent`           | 对外门面:运行期上下文解析、会话创建、统一追加 / 恢复 / 审批 / 一次性调用、单飞驱动、ReAct 循环、插件编程式入口                                                                    |
| `HitlAgentContext`    | 控制面配置(开关 / 策略 / 限额 / 阈值 / custom)                                                                                                  |
| `HitlAgentSession`    | 单 Session 数据面,提供 `last()` / `structureResult()` / `pendingMessages()` / `historyMessages()` / `onEvent` / `offEvent` / `fireEvent` |
| `HitlRequest`         | 输入请求(消息列表 + 轮次语义 `action`)                                                                                                         |
| `HitlMessage`         | 会话消息载体(user / assistant / system / tool / summary),负责与 `AiMessage` 互转                                                              |
| `HitlStructureResult` | 结构化输出结果(data / success / message)                                                                                                  |
| `HitlPromptInjector`  | 会话级额外系统提示注入器(`@FunctionalInterface`),由 `PromptInjectorPluginAdapter` 适配为 `PromptContributor`                                       |

### runtime 包

| 类                              | 职责                                                                                                                                           |
|--------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------|
| `HitlRuntimeContext`           | 运行期依赖接口:`model()` / `toolManager()` / `ragWorker()` / `skillsTools()` / `jsonSerializer()` / `toolPool()` / `embeddingCache()` / `plugins()` |
| `DefaultHitlRuntimeContext`    | 字段式默认实现:默认 `Json2Serializer`、`HitlAgent.SHARED_TOOL_POOL`;`embeddingCache` 为 null 时回退 `RagEmbeddingCache.sharedEmbeddingCache()`             |
| `ContextHitlRuntimeContext`    | 基于 `IContext` 按类型解析依赖;`plugins()` 返回 `ContextHitlPluginRegistry` 动态注册表                                                                       |
| `DelegatingHitlRuntimeContext` | 委托包装器:字段非空使用本类值,否则委托父上下文;提供链式 `withXxx`;`plugins()` 返回父与子注册表按 `HitlPluginRegistry.merge` 合并后的不可变注册表                                          |

### event / store / tool 包

| 类                              | 职责                                                                                                            |
|--------------------------------|---------------------------------------------------------------------------------------------------------------|
| `HitlAgentEvent`               | 统一事件对象(type / data / seq / timestamp)                                                                         |
| `HitlAgentEventType`           | 事件类型常量表(`echo_*` 回显类、`action_*` 控制类,事件值为小写下划线命名)                                                              |
| `HitlAgentSessionStore`        | 会话持久化抽象:`store(HitlAgentSession)` / `load(String sessionId)`                                                  |
| `DefaultHitlAgentSessionStore` | 默认文件系统存储:`StdConst.RUNTIME_PERSIST_DIR/agent-sessions/{sessionId}/data.json`(UTF-8 JSON,sessionId 白名单校验防路径穿越) |
| `HitlToolCallApproval` 等       | 审批模型与策略接口,内置 `AnyTagAllowHitlToolCallApprovalStrategy` / `FullAccessHitlToolCallApprovalStrategy`             |

### internal 支撑类

| 类                            | 职责                                                                                                               |
|------------------------------|------------------------------------------------------------------------------------------------------------------|
| `HitlEventEmitter`           | 事件构造与发射入口,统一调用 `session.fireEvent`                                                                               |
| `HitlToolCallExecutor`       | 工具调用执行:幂等跳过、审批、预执行、并行 / 超时、顺序对齐、单工具限额 / 熔断、工具事件;实际执行经 `ToolCallAround` 链                                         |
| `HitlContextInjector`        | 提示词槽位与工具阶段的注入门面,委托 `agent.injectContext`                                                                         |
| `HitlHistoryCompactor`       | 历史压缩兼容入口、总结结果重组、`ref://` 回收、头部未配对 tool 裁剪、置顶 system 合并                                                           |
| `HitlModelInvoker`           | 单轮模型推理:普通 `AiModel` 走 `generate`;`StreamAiModel` 走流式回调,含增量时发射 `echo_assistant_delta`,结束后合并为完整 `AssistantMessage` |
| `HitlPluginCoordinator`      | 管线构建与缓存、提示词槽位装配、工具阶段、消息编解码、消息阶段分发、压缩决策应用与历史归档                                                                    |
| `HitlPluginInvoker`          | 模型调用钩子与 `ModelCallAround` 链、`ToolCallAround` 链、工具审批策略链                                                           |
| `HitlSessionSupport`         | 会话运行时初始化 `ensureRuntime`、安全边界投递、插话与总结独占判定                                                                        |
| `HitlStructureResultSupport` | 结构化结果引导指令与临时结果工具构造、结果存储与完成判定                                                                                     |

### 平级包(与 `agent` 同级,位于 `i2f.ai.std`)

| 包         | 职责                                                                                                                                                                                                                                                                             |
|-----------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `service` | 声明式 AI 服务代理层:`HitlServices`、`@AiService` 等注解、`HitlServiceDynamicProxyHandler`、`HitlServiceToolManager`(请求级工具管理)、`HitlServiceEventConsumer`、`HitlServiceException`,详见 [10-services](10-services.md)                                                                             |
| `tool`    | 工具体系:`ToolManager` / `ToolRawDefinition` / `@Tool` 注解 / `ToolRawDefinitionBuilder` / `JsonSchema`,详见 [08-tools](08-tools.md)                                                                                                                                                   |
| `tools`   | 内置工具集:顶层 `CodecTools` / `CommandTools` / `DatetimeTools` / `FileToolUtils` / `LocalFileTools` / `NodejsTools` / `PowershellTools` / `PythonTools` / `SessionRecordTools` / `TruthStoreTools` 等;`core/` 下 `RecycleTools`(`ref://` 回收内容读取)、`DynamicToolLoaderTools`(动态工具发现 / 加载) |
| `rag`     | `RagWorker`(embedding 检索)、`RagEmbeddingCache`(`sharedEmbeddingCache()` 提供进程级共享单例)                                                                                                                                                                                              |
| `skill`   | `SkillsTools` / `SkillsHelper`(技能清单扫描与注入)                                                                                                                                                                                                                                      |
| `model`   | `AiModel` / `StreamAiModel` / 消息模型(`UserMessage` / `AssistantMessage` / `ToolMessage` 等)                                                                                                                                                                                       |

## 3. 对外 API 概览

```java
// 设置 / 替换 Agent 级运行期依赖上下文
public void setRuntimeContext(HitlRuntimeContext runtimeContext)

// 解析会话生效的运行期上下文:Session 指定优先,否则 Agent 自身(为 null 时懒创建默认实现)
public HitlRuntimeContext resolveRuntime(HitlAgentSession session)

// 创建 Session(只初始化数据面,不触发推理)
public HitlAgentSession createSession(HitlRequest request, HitlAgentContext ctx)

// 统一追加入口:消息入待投递队列;空闲则当前线程取得单飞锁同步驱动,运行中只入队立即返回
public HitlAgentSession append(HitlAgentSession session, HitlRequest append)
public HitlAgentSession appendMessage(HitlAgentSession session, HitlMessage message)

// 恢复驱动(空追加)
public HitlAgentSession resume(HitlAgentSession session)

// 审批回填后自动 resume
public HitlAgentSession resolveApproval(HitlAgentSession session, List<HitlToolCallApproval> approvals)

// 一次性阻塞调用:createSession + append;无有效消息时只初始化会话
public HitlAgentSession complete(HitlRequest request, HitlAgentContext ctx)

// 自动继续总结的便捷入口:等价于开启 enableAutoContinueSummary 后创建会话并驱动
public HitlAgentSession completeAutoContinue(HitlRequest request)
public HitlAgentSession completeAutoContinue(HitlRequest request, HitlAgentContext ctx)

// 插件编程式入口
public HitlAgent plugins(HitlPluginRegistry plugins)
public HitlAgent plugins(HitlAgentPlugin... plugins)
public HitlAgent addPlugin(HitlAgentPlugin... plugins)
public HitlPipeline resolvePipeline(HitlAgentSession session)   // 取缓存,脏或为空时双检重建
public HitlTurnContext createTurnContext(HitlAgentSession session)
public void injectContext(HitlAgentSession session, AiRequest modelReq)
```

## 4. 驱动模型概要

- **单飞驱动**:同一 Session 任意时刻只有一个驱动循环;`append` 时若 `running`
  只入队立即返回,空闲时调用线程同步驱动到下一暂停点或 `finish`;
- **ReAct 循环**:每轮依次检查中断开关 / 推理与工具次数上限 / 压缩策略 / 审批门 /
  结构化结果,详见 [01-architecture](01-architecture.md);
- **安全边界**:插话仅在安全边界投递(末条为带 `tool_calls` 的 assistant 时不投递;总结轮独占期间不投递);
- **可观测**:所有阶段以 `HitlAgentEvent` 发射,与状态变更严格同步有序,详见 [11-observability](11-observability.md)。

## 5. 插件体系概要

插件以 `HitlAgentPlugin` 为统一标识(`name()` / `order()` / `enabled(session)` / `failOpen()`),
按 11 类能力接口组织:提示词 `PromptContributor`、消息 `MessageLifecycleHook` / `MessageCodec`、
压缩 `HistoryCompressPolicy` / `SummaryGenerator`、模型 `ModelCallHook` / `ModelCallAround`、
工具 `ToolFilter` / `ToolContributor` / `ToolCallAround`、审批 `ApprovalPolicy`。

注册表统一抽象为 `HitlPluginRegistry` 接口(静态工厂 `empty()` / `of(...)` / `merge(...)`):

- `UnmodifiableHitlPluginRegistry`:不可变快照实现;
- `ContextHitlPluginRegistry`:容器动态实现,每次查询容器中全部 `HitlAgentPlugin` Bean;
- 合并优先级由低到高:内置插件 → 容器级(`runtime.plugins()`)→ Agent 级 → Session 级,同名后者覆盖。

内置插件与兼容适配器:`HitlBuiltinPlugins`(默认插件注册表)、`HitlLegacyAdapterPlugins`(控制面旧接口的适配注册表)。
完整机制见 [04-plugins](04-plugins.md)。

## 6. 会话持久化

`HitlAgentSessionStore` 抽象 `store(HitlAgentSession)` / `load(String sessionId)`,默认实现
`DefaultHitlAgentSessionStore` 将会话 JSON 序列化到 `runtime/persist/agent-sessions/{sessionId}/data.json`。
除运行时接线字段(运行锁 / 事件消费者 / 插件管线 / `ToolRawDefinition` 绑定字段等)与控制面中的接口 / Class 字段外,
会话状态均为 POJO / List / Map,可直接序列化快照;恢复后需重新 `onEvent` 注册与按需注入控制面配置。
