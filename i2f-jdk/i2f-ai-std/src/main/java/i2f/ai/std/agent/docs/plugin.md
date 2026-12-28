# HitlAgent 通用 Agent 底座 —— 插件化改造方案（plugin）

> 状态：已实施（阶段一/二/三均已落地，实施与验证记录见 §16）
> 所在模块：`i2f-jdk/i2f-ai-std`，包路径：`i2f.ai.std.agent`
> 关联文档：[framework.md](./framework.md)（框架设计）、[plan.md](./plan.md)（需求与设计）、[quickstart.md](./quickstart.md)
> （快速上手）、[todo.md](./todo.md)（待办清单）
> 依赖边界：仅使用 JDK 与 `i2f-jdk` 模块内既有能力（含 `i2f.context.std.IContext`），不引入三方依赖。

---

## 1. 背景与现状

> 说明：本节描述插件化改造前的基线流程与现状（改造动机），当前已落地的实际实现见 §3 之后的正文与 §16 实施记录。

### 1.1 现有流程骨架

改造前 `HitlAgent` 的流程顺序是固定写死在引擎与 `internal/*` 协作组件里的：

```
runGenerateLoop(session):
  中断/限额检查 → inferRound(session) → 总结结果拦截 → 压缩判定 → 审批门 → 结构化输出 → finish

inferRound(session):
  drainPendingMessages(轮首插话)
  → HitlMessage 转 AiMessage
  → HitlContextInjector.inject（提示词 / 主动RAG / 技能 / 工具）
  → HitlToolCallExecutor.execute（执行历史末条 assistant(tool_calls)）
  → HitlHistoryCompactor.recycleToolMessage（ref:// 回收）
  → drainPendingMessages(工具后插话)
  → mergeTopSystemMessage + 工具快照 + 结构化临时工具
  → HitlModelInvoker.invoke（generate / stream）
  → assistant 写历史 + 发射事件 + 单轮清理
```

### 1.2 现有零散扩展点

| 扩展点                            | 形态                                                         | 局限                                   |
|--------------------------------|------------------------------------------------------------|--------------------------------------|
| `HitlPromptInjector`           | 会话级函数式接口，返回 `List<String>`                                 | 只能注入系统提示词，插槽位置固定                     |
| `HitlToolCallInterceptor`      | 工具调用拦截器                                                    | 只能包裹 `ToolManager.callTool`          |
| `HitlToolCallApprovalStrategy` | 审批策略                                                       | 只能决定是否审批                             |
| `HitlRuntimeContext`           | 运行期依赖上下文（`ContextHitlRuntimeContext` 已支持从 `IContext` 解析依赖） | 只承载模型 / 工具 / RAG / 技能 / 池 / 缓存，不承载插件 |
| `HitlAgentContext`             | 大量布尔开关                                                     | 开关之间耦合，新能力只能继续加开关                    |

### 1.3 需要解决的问题

1. 协作组件在引擎中硬编码 `new HitlContextInjector(this)` 等，无法替换或组合；
2. 各注入点各自调用 `add(0, sysMsg)` 抢占列表头，提示词顺序依赖调用先后；
3. 消息生命周期（入队 / 投递 / 写历史 / 回填 / 归档）没有统一钩子；
4. 压缩逻辑（LRU 回收 / 截断 / 总结 / 归档）与引擎耦合，新策略只能改 `HitlHistoryCompactor`；
5. 模型调用前后没有统一扩展点（请求改写、模型路由、流式分片处理、响应后处理）；
6. 工具裁剪（LRU / 语义推荐 / 固定工具保护）与工具调用拦截分散在不同类中；
7. 扩展点装配没有统一入口，Agent 级 / Session 级覆盖能力不完整。

### 1.4 目标能力

- 提示词注入（分槽位、可排序、保留 KV Cache 顺序不变量）；
- 消息管理（准入 / 过滤 / 转换 / 扩展消息类型）；
- 消息阶段（统一的消息生命周期阶段钩子）；
- 消息压缩（可插拔压缩策略，引擎统一应用与归档）；
- 模型调用前处理、后处理（含模型路由、流式分片、around 重试 / 降级 / 短路）；
- 工具裁剪（过滤 / 推荐 / 保护名单 / 工具源）与调用拦截。

---

## 2. 设计目标与原则

1. **固定骨架 + 能力接口 + around 链**：不采用“通用事件总线 + 字符串
   key”式插件（类型不安全、可替换语义弱、顺序难保证）。引擎流程骨架固定，插件实现声明式能力接口（mixin），需要包裹语义的扩展点使用链式（FilterChain）。
2. **声明式装配**：插件作为对象/Bean 注册到 `IContext`，由 `HitlRuntimeContext` 解析；Agent 级、Session 级可编程式追加与覆盖。
3. **不变量仍由引擎守住**：审批门、限额、中断、`tool_calls/tool` 配对、KV Cache 顺序、`historyList + messageList`
   完整历史、快照序列化范围等由引擎统一保证，插件只做决策/变换。
4. **兼容优先**：现有控制面开关与旧扩展点（`HitlPromptInjector`、`HitlToolCallInterceptor`、`HitlToolCallApprovalStrategy`
   ）保留并通过适配器转成内置插件，现有调用方零改动。
5. **无状态插件**：插件自身不持有会话状态，环境依赖从回调参数中的 `HitlRuntimeContext`
   获取，会话数据写入 `session.extensions`（可序列化），插件可作为 Spring 单例跨会话复用。

---

## 3. 插件模型

### 3.1 标识接口

```java
public interface HitlAgentPlugin {
    default String name() {
        return getClass().getName();
    }

    default int order() {
        return 0;
    }                       // 同阶段排序，越小越先

    default boolean enabled(HitlAgentSession session) {
        return true;
    }

    default boolean failOpen() {
        return false;
    }                       // 变换/决策类异常时是否降级为忽略（默认 fail-fast）
}
```

- 一个插件类可同时实现多个能力接口，每个能力接口只对应一个扩展点，全部提供默认实现。
- `order` 只决定同阶段内顺序，跨阶段顺序由引擎骨架决定；around 链中 `order` 越小越靠外层。
- 相同 `name()` 的插件按合并优先级后者覆盖前者并移至尾部（见 §10 与 §3.3）。

### 3.2 能力接口（mixin）

| 扩展点         | 接口                                                  | 职责                                                       |
|-------------|-----------------------------------------------------|----------------------------------------------------------|
| 提示词注入       | `PromptContributor`                                 | 返回带槽位的系统提示词片段（`PromptSection`）                           |
| 消息管理 / 消息阶段 | `MessageLifecycleHook`                              | 在引擎定义的消息阶段回调（只读观察或输出变换）                                  |
| 消息类型扩展      | `MessageCodec`                                      | 自定义 `HitlMessage.Type` 与 `AiMessage` 的互转                 |
| 消息压缩        | `HistoryCompressPolicy`                             | 产出压缩决策（保留范围 / 摘要消息 / 是否暂停），由引擎应用                         |
| 模型调用前 / 后   | `ModelCallHook`                                     | 模型路由、请求改写、流式分片处理、响应后处理                                   |
| 模型调用 around | `ModelCallAround`                                   | 包裹模型调用：重试 / 降级 / 缓存 / 短路                                 |
| 工具裁剪        | `ToolFilter`                                        | 裁剪工具列表、贡献保护名单、过滤 / 排序                                    |
| 工具源（可选）     | `ToolContributor`                                   | 提供额外工具定义（非 `ToolManager` 来源）                             |
| 工具调用 around | `ToolCallAround`                                    | 包裹 `ToolManager.callTool`，兼容现有 `HitlToolCallInterceptor` |
| 审批          | `ApprovalPolicy`（适配 `HitlToolCallApprovalStrategy`） | 决定工具调用是否需要审批                                             |
| 压缩后摘要生成（可选） | `SummaryGenerator`                                  | 自定义总结轮的摘要生成方式                                            |

### 3.3 排序、启用与合并

-
插件注册表统一接口 `IHitlPluginRegistry`：`plugins()`、`pluginsOf(Class)`、`pluginOfName`、`contains`、`isEmpty`、`enabled(plugin, session)`
；静态工厂均上提到接口：`of(Collection)` / `of(HitlAgentPlugin...)` 返回不可变实现 `HitlPluginRegistry`
（空集合返回 `HitlPluginRegistry.EMPTY`），`of(IContext)` 返回容器动态实现 `ContextHitlPluginRegistry`；
- `HitlPluginRegistry` 构造时过滤 `null`，按 `order` 升序稳定排序（`Collections.sort` 稳定，`order`
  相同保持注册顺序），`plugins()` 返回不可变列表；
- `ContextHitlPluginRegistry` 基于 `IContext` 动态获取插件：每次 `plugins()` 查询 `getBeans(HitlAgentPlugin.class)`
  ，过滤 `null`
  后按 `order` 稳定排序（`List.sort` 稳定，同 `order` 保持容器返回顺序），context 为 null
  时为空（默认构造使用 `ListableNamingContext`）；
- `IHitlPluginRegistry.merge(IHitlPluginRegistry... registries)` 按优先级从低到高合并：同名 `name()`（为 null
  时以类名兜底）后者覆盖前者，并从原位置移除后追加到尾部；
  合并结果始终为不可变 `HitlPluginRegistry`，遇到动态注册表时按调用时的 `plugins()` 结果一次性快照；
  无“追加”配置项（追加需通过 `agent.addPlugin(...)` / `session.addPlugin(...)` 对当前注册表做 `merge`）；
- 插件集合确定后由 `HitlPipeline`
  解析出各能力列表（`promptContributors` / `messageLifecycleHooks` / `messageCodecs` / `historyCompressPolicies` /
  `summaryGenerators` / `modelCallHooks` / `modelCallArounds` / `toolFilters` / `toolContributors` / `toolCallArounds` / `approvalPolicies`）
  与 `messageCodec` 映射（按 `codec.type()` 精确查，重复 type 后者覆盖）；
- `HitlPipeline` 作为会话级**不可变快照**缓存在 `session.pluginPipeline`，`pluginPipelineDirty` 为脏标记，`ensurePipeline`
  双检重建；
  单轮推理过程中 `turn.pipeline` 不再变化；
- `enabled(session)` 在每轮/每次触发前判定，返回 `false` 直接跳过；变换/决策类插件（及 `enabled`
  判定）抛异常时走 `HitlPluginSupport.handleOrThrow`
  （`failOpen=true` 降级为忽略/禁用，否则抛出）；`MessageLifecycleHook` 的启用判定异常按观察类隔离 `echo_error`；
- 修改 `HitlAgentContext` 的旧开关等价于控制内置插件的 `enabled` 判断。

### 3.4 每轮上下文 `HitlTurnContext`

每轮推理创建一次，作为所有回调的参数载体（不进入 Session 快照）：

| 字段             | 说明                                                          |
|----------------|-------------------------------------------------------------|
| `session`      | 当前会话数据面                                                     |
| `agentContext` | 控制面配置                                                       |
| `runtime`      | 本轮生效的 `HitlRuntimeContext`（`agent.resolveRuntime(session)`） |
| `modelReq`     | 本轮模型请求 `AiRequest`（`beforeModel` / around 改写后会回写）           |
| `turnIndex`    | 本轮推理序号（对应 `currentInferCount`）                              |
| `extensions`   | 本轮临时扩展数据（Map，不持久化）                                          |
| `pipeline`     | 本轮生效的不可变插件管线快照 `HitlPipeline`                               |

便捷方法：`extensions()`（懒初始化 Map）、`extension(key, value)`、`getExtension(key)`。

### 3.5 组合语义与异常分级

| 类别                                                                                                                                                | 语义                                        | 异常处理                                                                                                                                                                                                    |
|---------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 观察类（`MessageLifecycleHook.onMessage`、`ModelCallHook.onChunk`、消息钩子的 `enabled` 判定）                                                                  | 顺序调用，不可改变流程                               | `HitlPluginSupport.isolateError` 隔离并发射 `echo_error`（格式 `plugin [name] error on action: 异常类全名: 消息`，`onMessage` 的 action 为 `onMessage:阶段名`，`onChunk` 为 `onChunk`）                                         |
| 变换类（`PromptContributor`、`MessageCodec`、`ToolFilter`、`ModelCallHook` 的 `resolveModel/beforeModel/afterModel`、`ToolContributor`、`SummaryGenerator`） | 按序归约：每个插件接收前一个结果并返回新结果（返回 null 多数表示保持当前值） | `HitlPluginSupport.handleOrThrow`：默认 fail-fast 进入 `error` 状态；`failOpen=true` 降级忽略继续执行                                                                                                                   |
| 决策类（`HistoryCompressPolicy`、`ApprovalPolicy`）                                                                                                     | 各插件给出决策，引擎裁决并统一应用                         | 同上（`failOpen=true` 忽略该插件，否则 fail-fast）                                                                                                                                                                  |
| around 链（`ModelCallAround`、`ToolCallAround`）                                                                                                      | 责任链包裹，终点是引擎默认实现                           | 模型链异常由 `HitlPluginInvoker.invokeModelChain` 统一转换（`Error` 重抛、`RuntimeException` 原样、checked 包装 `IllegalStateException("model invoke error: " + msg)`）后进入 `error`；工具链异常由 `HitlToolCallExecutor` 生成错误占位并计失败 |

`HitlPluginSupport.toRuntime(action, plugin, e)` 统一转换规则：`RuntimeException` 原样返回、`Error` 重抛、checked 异常包装为
`IllegalStateException("plugin [" + name + "] failed on " + action + ": " + msg, e)`（`name` 为空时用 `unknown-plugin`）。
`failOpen()` 已作为 `HitlAgentPlugin` 默认方法提供（默认 `false`）。

---

## 4. 扩展点总览（与现有流程的映射）

| 现有流程位置                                                     | 改造后的插件扩展点                                                                          | 内置默认实现（原组件迁移）                                                                         |
|------------------------------------------------------------|------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------|
| `HitlContextInjector.injectPrompt`（外部提示词）                  | `PromptContributor`（`DYNAMIC_TURN` 槽位）                                             | `PromptInjectorPluginAdapter`（`adapter:prompt-injector`，order=`MAX_VALUE`）            |
| `HitlContextInjector.injectTools` 的动态工具提示                  | `PromptContributor`（`TOOL_DYNAMIC` 槽位）                                             | `DynamicToolPromptContributor`（`builtin:prompt:dynamic-tool-loader`, 100）             |
| `HitlContextInjector.injectSkills`（技能清单）                   | `PromptContributor`（`SKILL_LIST` 槽位）                                               | `SkillListPromptContributor`（`builtin:prompt:skill-list`, 200）                        |
| `HitlContextInjector.recommendSkills`（技能推荐）                | `PromptContributor`（`SKILL_RECOMMEND` 槽位）                                          | `SkillRecommendPromptContributor`（`builtin:prompt:skill-recommend`, 300）              |
| `HitlContextInjector.injectPositiveRag`（主动 RAG）            | `PromptContributor`（`RAG_POSITIVE` 槽位）                                             | `PositiveRagPromptContributor`（`builtin:prompt:positive-rag`, 400）                    |
| `inferRound` 消息转换、`drainPendingMessages`、写历史               | `MessageLifecycleHook`（各阶段）+ `MessageCodec`                                        | 无默认插件（引擎直接完成）                                                                         |
| `HitlHistoryCompactor.recycleToolMessage`                  | 非插件：引擎在工具执行后直接调用（`ref://` 回收）                                                      | 保留在 `HitlHistoryCompactor`，不属于压缩策略                                                    |
| `HitlHistoryCompactor.truncateOrCompressMessageList`（决策部分） | `HistoryCompressPolicy` + `SummaryGenerator`                                       | `DefaultHistoryCompressPolicy`（`builtin:compress:default`, 1000）                      |
| `HitlHistoryCompactor.resolvedSummaryResult`（总结结果重组）       | 非插件：引擎在循环中调用（归档与替换由引擎统一完成）                                                         | 保留在 `HitlHistoryCompactor`                                                            |
| `HitlModelInvoker.invoke`                                  | `ModelCallHook`（`resolveModel/beforeModel/onChunk/afterModel`） + `ModelCallAround` | 内置调用终点 `HitlModelInvoker.invoke`（`generate` / `stream` 合并）                            |
| `HitlContextInjector.filterTools / isFixedTool`            | `ToolContributor` + `ToolFilter` + 保护名单                                            | `LruToolFilter`（`builtin:tool:lru-filter`, 1000）                                      |
| `HitlToolCallExecutor` 的 `callTool` 调用点                    | `ToolCallAround`                                                                   | `ToolCallInterceptorPluginAdapter`（`adapter:tool-call-interceptor`，order=`MAX_VALUE`） |
| `onToolCallsApproval`                                      | `ApprovalPolicy`                                                                   | `ApprovalStrategyPluginAdapter`（`adapter:approval-strategy`, 0）                       |
| `HitlMessage.toAiMessage`                                  | `MessageCodec`（扩展自定义类型）                                                            | 标准类型（user/assistant/system/tool/summary）仍由 `HitlMessage` 内置转换完成，codec 未命中回退内置         |

---

## 5. 提示词注入插件

### 5.1 槽位定义

改造前 `HitlContextInjector` 通过调用顺序 + `add(0, ...)` 逆序前置注入，最终 `modelReq.messageList` 中的系统消息从列表头到对话消息的顺序为：

1. 动态工具提示（`DynamicToolLoaderTools.SYSTEM_PROMPT`，`echo_dynamic_tool`）
2. 技能清单（`echo_skill`）
3. 技能推荐（`echo_system_inject`）
4. 主动 RAG 检索结果（`echo_system_inject`）
5. 外部额外提示词（`HitlPromptInjector`，`echo_system_inject`）

这条顺序对应 KV Cache 不变量：**越稳定的内容越靠前，越动态的内容越靠近对话消息**。插件化后*
*禁止插件直接操作 `modelReq.messageList`
的头部位置**，改为声明槽位（装配时按槽位正序拼装，替代原来的逆序 `add(0, ...)`）：

```java
public enum PromptSlot {
    STABLE_SYSTEM,      // 稳定系统提示词（最靠近列表头，无内置贡献者）
    TOOL_DYNAMIC,       // 动态工具加载提示
    SKILL_LIST,         // 技能清单
    SKILL_RECOMMEND,    // 技能推荐
    RAG_POSITIVE,       // 主动 RAG 结果
    DYNAMIC_TURN        // 外部/每轮动态提示词（最靠近对话消息）
}

public interface PromptContributor extends HitlAgentPlugin {
    List<PromptSection> contribute(HitlTurnContext ctx);
}

// PromptSection 字段（@Data 数据对象）：
//   slot       槽位，默认 DYNAMIC_TURN（为空时按 DYNAMIC_TURN 处理）
//   order      同槽位内排序，越小越靠前，默认 0
//   content    提示词内容（null 或空白内容由引擎忽略）
//   eventType  回显事件类型，默认 echo_system_inject（PromptSection.of 会容错空值）
// 静态工厂：PromptSection.of(slot, content) / PromptSection.of(slot, order, content, eventType)
```

内置 `PromptContributor`（`HitlBuiltinPlugins` 注册，均为最低优先级）：

| 插件                                   | name                                 | order               | 槽位                | 事件类型                 | 启用条件（控制面开关）                                                                                               |
|--------------------------------------|--------------------------------------|---------------------|-------------------|----------------------|-----------------------------------------------------------------------------------------------------------|
| `DynamicToolPromptContributor`       | `builtin:prompt:dynamic-tool-loader` | 100                 | `TOOL_DYNAMIC`    | `echo_dynamic_tool`  | `enableTools && enableLruTools`，内容为 `DynamicToolLoaderTools.SYSTEM_PROMPT`                                |
| `SkillListPromptContributor`         | `builtin:prompt:skill-list`          | 200                 | `SKILL_LIST`      | `echo_skill`         | `enableSkills && enableTools`，需 `runtime.skillsTools()` 非空且清单非空                                           |
| `SkillRecommendPromptContributor`    | `builtin:prompt:skill-recommend`     | 300                 | `SKILL_RECOMMEND` | `echo_system_inject` | `enableSkills && enableTools && enableSkillRecommend`，且 `skillsTools` / `ragWorker`（含模型）非空、最后一条标准消息为 user |
| `PositiveRagPromptContributor`       | `builtin:prompt:positive-rag`        | 400                 | `RAG_POSITIVE`    | `echo_system_inject` | `enableRags && enablePositiveRag`，且 `ragWorker`（含模型）非空、最后一条标准消息为 user 且文本非空                               |
| `PromptInjectorPluginAdapter`（旧 API） | `adapter:prompt-injector`            | `Integer.MAX_VALUE` | `DYNAMIC_TURN`    | `echo_system_inject` | `session.getPromptInjector() != null`（动态读取，每次触发重新获取）                                                      |

### 5.2 装配与事件

- 引擎（`HitlPluginCoordinator.applyPromptContributors`）遍历启用的 `PromptContributor` 收集 `PromptSection`，忽略 `null` 与
  `content` 为 `null`/纯空白的片段；
- 按 `(slot.ordinal(), section.order)` 稳定排序（同槽位同 order 保持注册顺序），槽位正序即系统消息前缀从列表头到对话消息的顺序；
- 按排序正序逐个发射回显事件：事件类型取 `section.eventType`（为空时默认 `echo_system_inject`），data 为
  `HitlMessage.fromAiMessage(new SystemMessage(content))`；
- 拼接方式：以排序后的片段构造 `SystemMessage` 前缀，统一重建 `modelReq.messageList = prefix + 原有消息列表`
  （不逐个 `add(0)`）；
- 装配时机：**消息转换之后、工具阶段之前**；仍保持 `enableMergeTopSystemMessage` 的合并置顶逻辑不变（在槽位装配与工具阶段之后、模型调用前）；
- 注入内容仍是临时消息，**不写入** `session.messageList`；
- 兼容：`PromptInjectorPluginAdapter` 将 `HitlPromptInjector.inject(session)`
  返回的非空白字符串按返回顺序逐个转为 `DYNAMIC_TURN`
  片段（片段 `order` 从 0 递增），保持“返回列表顺序 = 最终 system 顺序、最靠近对话消息”的旧语义；
- 异常：`contribute` 异常按变换类处理（`HitlPluginSupport.handleOrThrow`，`failOpen=true` 时忽略）。

---

## 6. 消息管理与消息阶段插件

### 6.1 阶段枚举

`HitlMessageStage` 由引擎定义并在固定位置触发（不开放自定义字符串阶段）；所有钩子为 `void`，只能观察或**原地规范化**当前消息对象，
历史列表结构写入与配对修复由引擎统一完成：

| 阶段                     | 触发时机                                                           | 当前消息                              | 可做操作                                  |
|------------------------|----------------------------------------------------------------|-----------------------------------|---------------------------------------|
| `APPEND_ENQUEUED`      | `append` 入队后（释放会话锁后逐条触发）                                       | 入队消息                              | 观察 / 原地规范化                            |
| `INTERJECT_DELIVERED`  | `drainPendingMessages` 投递时（`echo_interject` 之后、写入历史之前）         | 投递消息                              | 观察 / 原地规范化                            |
| `HISTORY_READY`        | 每轮 `inferRound` 消息转换前（逐条）                                      | 历史消息                              | 观察 / 原地改写（随后由 `toAiMessage` 转换）       |
| `ASSISTANT_RECEIVED`   | 模型返回并写入历史前（`fromAiMessage` 之后、`messageList.add` 之前）            | assistant 消息                      | 观察 / 原地规范化                            |
| `TOOL_REQUESTS_PARSED` | assistant 携带 `tool_calls`、进入审批判定前（`applyToolCallApprovalGate`） | assistant 消息                      | 观察 / 改写调用列表（钩子后引擎重新 `toAiMessage` 读取） |
| `TOOL_RESULT_APPENDED` | 工具结果回填历史时（回填写入后，含预执行结果）                                        | tool 消息                           | 观察 / 原地规范化                            |
| `HISTORY_COMPRESSED`   | 压缩 / 截断 / 总结替换历史后                                              | `null`（历史见 `session.messageList`） | 观察                                    |
| `HISTORY_ARCHIVED`     | 被丢弃消息深拷贝归档到 `historyList` 后（逐条）                                | 归档消息副本                            | 观察                                    |
| `SUMMARY_RESOLVED`     | 总结结果重组历史后                                                      | `null`（历史见 `session.messageList`） | 观察                                    |
| `TURN_FINISHED`        | 单轮末尾清理前（`ECHO_PROGRESS("推理完成")` 之后）                            | `null`                            | 观察                                    |

```java
public interface MessageLifecycleHook extends HitlAgentPlugin {
    default void onMessage(HitlMessageStage stage, HitlTurnContext ctx, HitlMessage msg) {
    }
}
```

- 钩子按 `HitlPipeline.messageLifecycleHooks()` 顺序逐个触发，每次触发前判定 `enabled(session)`；
- 异常隔离：`enabled` 判定异常以 action=`enabled`、`onMessage` 异常以 action=`onMessage:阶段名` 通过 `echo_error` 上报（格式见
  §3.5），不影响主流程。

### 6.2 扩展消息类型

`HitlMessage.Type` 是开放字符串，但 `HitlMessage.toAiMessage()` 只识别 `user / assistant / system / tool / summary`
等标准类型，其余类型会被跳过。
插件要引入新消息类型，需同时提供 `MessageCodec`（继承 `HitlAgentPlugin`）：

```java
public interface MessageCodec extends HitlAgentPlugin {
    String type();                                 // 扩展消息类型常量

    AiMessage toAiMessage(HitlMessage msg);        // 自定义类型 → AiMessage

    default HitlMessage fromAiMessage(AiMessage msg) { // 默认返回 null，表示不处理
        return null;
    }

    default HitlMessage copy(HitlMessage msg) {        // 默认返回 msg.copy()
        return msg == null ? null : msg.copy();
    }
}
```

引擎（`HitlPluginCoordinator`）转换与归档时优先查插件注册的 `MessageCodec`，未命中再走内置逻辑：

- `toAiMessage(session, msg)`：按 `msg.getType()` 在 `HitlPipeline.messageCodec(type)` 精确查（重复 `type()` 时同管线内后者覆盖）；
  codec 启用且返回非 null 时采用，否则回退 `msg.toAiMessage()`；
- `fromAiMessage(session, aiMsg)`：按管线顺序遍历启用的 codec，取**首个返回非 null** 的结果；均未命中时回退
  `HitlMessage.fromAiMessage(aiMsg)`；
- `copyMessage(session, msg)`：按类型精确查 codec 并启用时优先 `codec.copy(msg)`（非 null 采用），否则 `msg.copy()`；
  归档（`archiveDiscardedHistory`）深拷贝走此入口；
- `toAiMessage` / `fromAiMessage` / `copy` 抛异常按变换类处理（`HitlPluginSupport.handleOrThrow`，`failOpen=true` 时回退内置）。

### 6.3 持久化约定

- 插件状态不放在插件字段里（插件实例跨会话共享），统一写入 `session.extensions`（随快照保存）或 `session.cache`
  （仅内存，transient）；
- `HitlAgentSession` 中与插件相关的运行时接线字段：`promptInjector`、`plugins`（`IHitlPluginRegistry`
  ，默认 `HitlPluginRegistry.EMPTY`）、
  `pluginPipeline`（默认 null）、`pluginPipelineDirty`（默认 true 的 volatile 标记），均为 `transient` + Lombok
  `@EqualsAndHashCode.Exclude @ToString.Exclude`；`setPlugins` 会置 `pluginPipelineDirty = true`；
- 快照恢复后，不随快照恢复的插件由使用方重新装配（与现有控制面接口字段一致）；会话级 `plugins` 与 `promptInjector` 同样不随快照恢复。

---

## 7. 消息压缩插件

### 7.1 决策与应用分离

把 `HitlHistoryCompactor` 的“如何触发 / 保留哪些 / 如何总结”抽象为策略，**插件只产出决策，引擎统一应用**，
避免插件直接替换 `session.messageList` 破坏约束：

```java
public interface HistoryCompressPolicy extends HitlAgentPlugin {
    CompressDecision decide(HitlTurnContext ctx, List<HitlMessage> history);
}

// CompressDecision 字段（@Data 数据对象）：
//   triggered        是否触发压缩（false 表示策略不命中）
//   messageList      压缩后保留的完整消息列表（替换 session.messageList）
//   summaryMessage   需要追加的摘要消息（如总结轮），可为 null
//   pauseAfter       是否在总结完成后暂停 summary_done（当前预留，未使用）
//   reason           诊断信息（可选）
// 静态工厂：CompressDecision.notTriggered() / CompressDecision.triggered(messageList)
```

引擎（`HitlPluginCoordinator.applyHistoryCompress`）收到决策后统一执行：

1. 按管线顺序询问启用的 `HistoryCompressPolicy`，取**首个 `triggered=true`** 的决策（返回 `null` 或 `triggered=false`
   视为不命中）；无命中返回 `false`；
2. 组装 `effectList = decision.messageList`（可空），`decision.summaryMessage` 非空时追加到尾部；
3. `trimHeadUnpairedToolCalls(effectList)` 配对修复；
4. `archiveDiscardedHistory(session, history, effectList, turn)`：按对象身份判定未保留的消息 → `agent.copyMessage`（codec
   优先）深拷贝
   → 追加到 `session.historyList`（`enableKeepHistoryList=false` 时不归档）→ 逐条触发 `HISTORY_ARCHIVED`；
5. `session.setMessageList(new CopyOnWriteArrayList<>(effectList))`；
6. 触发 `HISTORY_COMPRESSED` 阶段钩子（`msg=null`），返回 `true`。

### 7.2 内置默认策略

- 原 `truncateOrCompressMessageList`（截断模式 / 总结模式）合为单个内置策略 `DefaultHistoryCompressPolicy`
  （`builtin:compress:default`，order=1000，`enabled = ctx.isEnableTruncateHistory()`），仅当没有自定义策略命中时生效；
  截断模式与总结模式由 `enableSummaryHistory` 在内置策略内部区分；
- 触发条件：从尾部倒序累计**标准类型消息**数量达到 `maxHistoryCount` 才触发（未达到不处理）；
- 截断模式：保留位于截断窗口前的第一条 system、第一条 user（任务总目标）与最后一条 user（最后指令），并补齐移除位置；
- 总结模式：额外腾出一个位置，若最后一条有效标准助手消息则清空其 `tool_calls`（保持配对），并通过 `SummaryGenerator` 生成摘要消息；
  `SummaryGenerator` 取首个启用者，返回 `null` 或异常处理失败时回退内置摘要消息 `HitlMessage.fromSummary(true)`；
- `enableTruncateHistory` / `enableSummaryHistory` / `maxHistoryCount` 仅控制内置策略；
- `ref://` 回收不属于替换历史列表的压缩，**仍保留在 `HitlHistoryCompactor.recycleToolMessage`**（引擎在工具执行后直接调用，
  非插件；映射非空或变化时发射 `echo_recycle_map`）；
- `resolvedSummaryResult` 的总结结果重组仍保留在 `HitlHistoryCompactor`（由循环调用，非插件）：重组丢弃消息归档
  （逐个 `HISTORY_ARCHIVED`）→ 替换历史 → 触发 `SUMMARY_RESOLVED` 钩子；追加的 `summary all.` 与 `continue` 用户消息均经
  `agent.fromAiMessage` 转换（codec 优先）。

---

## 8. 模型调用前后处理插件

### 8.1 两类钩子

```java
public interface ModelCallHook extends HitlAgentPlugin {
    default AiModel resolveModel(HitlTurnContext ctx, AiModel origin) {
        return origin;
    }

    default AiRequest beforeModel(HitlTurnContext ctx, AiRequest req) {
        return req;
    }

    default void onChunk(HitlTurnContext ctx, AssistantMessageChunk chunk) {
    }

    default AssistantMessage afterModel(HitlTurnContext ctx, AiRequest req, AssistantMessage resp) {
        return resp;
    }
}

public interface ModelCallAround extends HitlAgentPlugin {
    AssistantMessage invoke(HitlTurnContext ctx, AiRequest req, ModelCallChain next) throws Throwable;
}
```

执行顺序（`HitlPluginInvoker.invokeModelWithPlugins`）：

```
resolveModel（路由，按序询问启用的 hook，非 null 结果覆盖当前模型；最终为 null 抛 "model is null, please set model!"）
→ beforeModel（改写消息、工具、参数；非 null 覆盖并回写 turn.modelReq）
→ （ctx.enableEchoRequestPayload）echo_request_payload
→ echo_progress("模型推理中...")
→ ModelCallAround 链（索引 0 最外层；重试 / 降级 / 缓存 / 短路），终点为内置调用
    HitlModelInvoker.invoke(session, model, req, chunkListener)
→ 流式：每个有效分片先触发启用 hook.onChunk（异常隔离），再在包含增量内容时发送 echo_assistant_delta
→ afterModel（按序归约响应；返回 null 或 around 返回 null 均抛 "model generate result is null!"）
```

### 8.2 约束

- **流式兼容**：`StreamAiModel` 走流式时，分片回调先触发启用 hook 的 `onChunk`（观察类，异常隔离 `echo_error`
  ，action=`onChunk`），
  随后由引擎发送 `echo_assistant_delta`；`afterModel` 只作用于分片合并后的完整 `AssistantMessage`。未实现 `onChunk`
  的插件在流式模式下自然跳过；
- **短路返回**：`ModelCallAround` 短路返回的 `AssistantMessage` 必须走后续统一路径（写入 `modelReq`
  与 `session.messageList`、发射
  `assistant` / `request_tool` 事件），不允许绕过；若链路返回 `null`
  ，引擎抛 `IllegalStateException("model generate result is null!")`；
- **`afterModel` 修改工具调用**：若 `afterModel` 新增或修改 `tool_calls`，后续审批与执行流程按修改后的结果进行，引擎重新读取
  `resp.getToolCallRequestList()`，且 `fromAiMessage` 转换与 `ASSISTANT_RECEIVED` 阶段钩子发生在这些步骤之后；
- **空结果**：模型响应当前为 `null` 仍按现有逻辑抛 `IllegalStateException`（进入 `error` 状态），`errorMessage` 为
  `异常类全名 + ": " + 消息`；
- **回显事件**：`echo_request_payload`、`echo_progress`、`echo_assistant_delta`、`assistant`、`request_tool` 仍由引擎在固定位置发射，
  插件不直接调用 `HitlEventEmitter`；
- `enableEchoRequestPayload` 的 `echo_request_payload` 位于 `beforeModel` 之后、`echo_progress("模型推理中...")` 与实际调用之前；
- 链路异常转换：`ModelCallAround` / 终点抛出的 `Error` 重抛、`RuntimeException` 原样、checked 异常包装为
  `IllegalStateException("model invoke error: " + msg, e)`（`invokeModelChain`）。

---

## 9. 工具裁剪与调用拦截插件

### 9.1 工具提供与裁剪链

拆分原 `HitlContextInjector.filterTools` 的混合逻辑（`HitlPluginCoordinator.applyToolStage`，仅 `ctx.enableTools=true`）：

```
工具源：runtime.toolManager().listTools() + 启用的 ToolContributor.contributeTools(turn)
→ 保护名单初值：isFixedTool 命中名
→ 收集启用的 ToolFilter 并补充其 protectedToolNames(turn)
→ ToolFilter 链按序归约（返回 null 保持当前列表）
→ 引擎按来源顺序恢复被裁剪掉的受保护工具（追加到列表尾部）
→ 逐个发射 DEFINITION_TOOL 并填充 modelReq.toolList
```

```java
public interface ToolFilter extends HitlAgentPlugin {
    default List<ToolDefinition> filter(HitlTurnContext ctx, List<ToolDefinition> tools) {
        return tools;
    }

    default Set<String> protectedToolNames(HitlTurnContext ctx) {
        return Collections.emptySet();
    }
}

public interface ToolContributor extends HitlAgentPlugin {
    List<ToolDefinition> contributeTools(HitlTurnContext ctx);
}
```

- 保护名单由引擎做最终保底（`isFixedTool` 静态规则 + 各过滤器 `protectedToolNames`），插件裁剪不会误伤框架固定工具；
- 内置 `LruToolFilter`（`builtin:tool:lru-filter`, order=1000，`enabled = enableTools && enableLruTools`）读取控制面
  `enableLruTools / maxLruToolsCount / enableLruToolRecommend / lruToolRecommendCount`：
  保留窗口前部 `keepHeadCount = max(3, maxLruToolsCount * 25%)` 的高频工具 + 语义推荐工具（`enableLruToolRecommend`
  且 `ragWorker`
  含模型、最后一条标准消息为 user） + 剩余 LRU 工具，截断至 `maxLruToolsCount`
  ；框架固定工具固定追加，并回写 `session.lruToolNames`；
- `echo_lru_tools` 不在工具阶段发射：LRU 名称列表还会在工具执行时被「实际被调用」（调用前确定）与「动态加载」（工具调用完成后确定）
  提升，因此在 `inferRound` 中工具调用完成之后、模型调用之前一步统一发射 `session.lruToolNames` 的拷贝
  （`enableTools && enableLruTools`）；payload 不等同于 `definition_tool` 暴露全集（详见 [framework.md](./framework.md) §6）；
- 过滤链异常按变换类处理（`failOpen=true` 时保留当前列表）；`ToolContributor` 异常同理；
- `ToolFilter` 只影响本轮暴露给模型的工具列表，`session.toolList` 快照记录裁剪后的结果（不含结构化临时工具）。

### 9.2 工具调用 around

```java
public interface ToolCallAround extends HitlAgentPlugin {
    Object callTool(HitlTurnContext ctx, ToolBaseCallRequest request,
                    ToolManagerContract manager, ToolCallChain next) throws Throwable;
}
```

- 执行入口：`HitlToolCallExecutor` 在 `toolManager.support(request)` 校验后统一调用
  `agent.invokeToolCallAround(session, turn, request, toolManager)`，执行启用的 `ToolCallAround` 链（索引 0 最外层，终点
  `manager.callTool(request)`）；
- 旧 `ctx.toolCallInterceptor` 经 `ToolCallInterceptorPluginAdapter`（`adapter:tool-call-interceptor`
  ，order=`Integer.MAX_VALUE`，
  仅拦截器非 null 时启用）适配为链最内层，每次调用时动态读取；读取为 null 时走 `next.proceed(request)`，非 null 时调用
  `interceptor.callTool(request, manager)`（由拦截器决定是否委托 `manager.callTool(request)`）；
- 审批拒绝、单工具限额 / 同参数失败熔断、预执行结果、结构化临时工具等判定仍由 `HitlToolCallExecutor` 在进入调用链之前完成，插件不可绕过；
- 链异常仍按现有规则生成错误占位 `ToolMessage` 并计入同参数失败计数。

---

## 10. 与 IContext / HitlRuntimeContext 的集成

### 10.1 解析入口

`HitlRuntimeContext` 增加插件解析方法，保持“全部为无参获取方法”的风格：

```java
public interface HitlRuntimeContext {
    // ... 现有 7 项依赖 ...
    default IHitlPluginRegistry plugins() {
        return HitlPluginRegistry.EMPTY;
    }
}
```

- `ContextHitlRuntimeContext.plugins()`：返回 `new ContextHitlPluginRegistry(context)` 动态注册表（每次 `plugins()` 查询
  `context.getBeans(HitlAgentPlugin.class)` 并过滤 null、按 order 稳定排序；context 为 null 时为空）；
- `DefaultHitlRuntimeContext`：字段 `plugins` 类型 `IHitlPluginRegistry`，默认 `HitlPluginRegistry.EMPTY`，`plugins()`
  返回非空值（为 null 回退 EMPTY）；
- `DelegatingHitlRuntimeContext`：字段 `plugins` 默认 null，提供 `withPlugins(IHitlPluginRegistry)`（直接赋值，传 null
  恢复委托父）与
  `withPlugins(HitlAgentPlugin...)`（`IHitlPluginRegistry.of(plugins)`）；`plugins()` 子为 null
  时直接委托 `parent.plugins()`，
  否则返回 `IHitlPluginRegistry.merge(parent.plugins(), plugins)` 合并视图；
- `HitlAgent` 提供 `plugins(IHitlPluginRegistry)` / `plugins(HitlAgentPlugin...)`
  （覆盖式）与 `addPlugin(HitlAgentPlugin...)`（对当前注册表
  `merge` 追加）；`HitlAgentSession`
  提供 `setPlugins` / `pluginRegistry()` / `plugins(...)` / `addPlugin(...)`（`setPlugins` 置脏
  `pluginPipelineDirty=true`）。

### 10.2 合并优先级

插件来源从低到高（`HitlPluginCoordinator.buildPipeline`）：

```
内置默认插件（HitlBuiltinPlugins.registry()，固定最低优先级）
→ 旧 API 适配器（HitlLegacyAdapterPlugins.registry()）
→ IContext 容器插件（runtime.plugins()，getBeans(HitlAgentPlugin.class)）
→ Agent 级编程式插件（agent.getPlugins()）
→ Session 级编程式插件（session.pluginRegistry()）
```

合并规则：

- `IHitlPluginRegistry.merge(IHitlPluginRegistry...)` 按上述顺序逐个合并，同名 `name()`（为 null
  时取类名）后者覆盖前者并移至尾部，对动态注册表按调用时快照合并；无“追加”配置项；
- 注册表内部按 `order()` 稳定排序（`order` 相同保持注册顺序）；各能力接口通过 `IHitlPluginRegistry.pluginsOf(type)` 取出各自列表；
- `HitlPipeline` 作为不可变快照缓存在 `session.pluginPipeline`，`pluginPipelineDirty=true` 或快照为空时在 `ensureRuntime`
  中以会话锁双检重建；`drive` 开头强制置脏（运行时上下文/插件可能已变），`setPlugins` 置脏。

### 10.3 容器接入示例

- Spring 环境：`HitlRuntimeContext` Bean 为 `new ContextHitlRuntimeContext(new SpringContext(applicationContext))`，插件声明为
  Spring Bean 即可被 `getBeans(HitlAgentPlugin.class)` 收集，`AiAgentAutoConfiguration` 无需改动；
- 非 Spring：使用 `ListableNamingContext` 注册插件实例，或直接调用 Agent / Session 的编程式入口。

---

## 11. 引擎改造与兼容策略

### 11.1 `HitlPipeline`

- `HitlPipeline` 由合并后的 `IHitlPluginRegistry`
  解析出各能力接口列表（`promptContributors` / `messageLifecycleHooks` / `messageCodecs` /
  `historyCompressPolicies` / `summaryGenerators` / `modelCallHooks` / `modelCallArounds` / `toolFilters` / `toolContributors` /
  `toolCallArounds` / `approvalPolicies`）与 `messageCodec` 映射（按 `type()` 精确查，重复后者覆盖），并提供
  `enabledSummaryGenerator(session)`（取首个启用摘要生成器）；
- 快照缓存于 `session.pluginPipeline`（`transient`），`pluginPipelineDirty`（`transient volatile`）为脏标记；
  构造时若传入的是动态注册表（非 `HitlPluginRegistry`），先通过 `IHitlPluginRegistry.of(registry.plugins())`
  一次性快照，避免各能力列表重复查询容器；
  `ensureRuntime` / `ensurePipeline` 在脏或为空时以会话锁双检重建，`drive` 开头强制置脏，`setPlugins` 置脏；
- 每轮 `createTurnContext` 将快照写入 `turn.pipeline`，单轮内不再变化，`inferRound` 只按骨架调用对应阶段；
- `HitlPipeline` 属于运行时接线，不参与 Session 快照（与 `runtimeContext` 同级别处理）。

### 11.2 内置插件与旧 API 适配

| 旧 API                                                                                        | 适配方式                                                                                                                                                                                                                                                   |
|----------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `session.promptInjector(...)`                                                                | `PromptInjectorPluginAdapter`（`adapter:prompt-injector`）：`PromptContributor`，`DYNAMIC_TURN` 槽位、order=`Integer.MAX_VALUE`，`enabled` 为注入器非空，逐条片段 order 递增                                                                                                |
| `ctx.toolCallInterceptor`                                                                    | `ToolCallInterceptorPluginAdapter`（`adapter:tool-call-interceptor`）：`ToolCallAround`，order=`Integer.MAX_VALUE`（位于最内层），仅拦截器非空时启用，动态读取，null 时 `next.proceed(request)`                                                                                    |
| `ctx.toolCallApprovalStrategy`                                                               | `ApprovalStrategyPluginAdapter`（`adapter:approval-strategy`）：`ApprovalPolicy`，order=0，始终启用并动态读取，未配置时回退 `HitlAgent.DEFAULT_TOOL_CALL_APPROVAL_STRATEGY`                                                                                                 |
| `ctx` 的全部开关                                                                                  | 由内置默认插件读取，保持行为不变                                                                                                                                                                                                                                       |
| `HitlContextInjector` / `HitlHistoryCompactor` / `HitlToolCallExecutor` / `HitlModelInvoker` | 保留类与公开静态方法（如 `isFixedTool`、`findLastStdMessage`、`isStdType`、`trimHeadUnpairedToolCalls`、`makeStructureResultTool` 等），部分变为兼容门面（如 `HitlContextInjector.inject` 委托 `agent.injectContext`、`truncateOrCompressMessageList` 委托 `agent.applyHistoryCompress`） |

说明：`HitlHistoryCompactor.recycleToolMessage`（`ref://` 回收）与 `resolvedSummaryResult`（总结结果重组）**不属插件**，
仍由引擎直接调用；旧 API 适配器固定位于内置默认插件之后、容器/Agent/Session 插件之前（同名可被高优先级同名插件覆盖）。

### 11.3 线程模型与事件归属

- 阶段钩子与模型调用钩子在驱动线程执行（持有单飞锁）；工具调用 around 在 `toolPool` 线程执行；
- 接口文档需明确线程归属，插件内不得长时间阻塞（避免会话长期占用）；
-

回显与控制事件统一由引擎发射（`echo_progress` / `echo_interject` / `echo_dynamic_tool` / `echo_skill` / `echo_system_inject` /
`definition_tool` / `echo_lru_tools` / `echo_tool` / `tool` / `echo_recycle_map` / `echo_request_payload` / `echo_assistant_delta` /
`assistant` / `request_tool` / `action_*`），保证事件顺序与 `eventSeq` 一致；插件反馈通过返回值或 `PromptSection`
事件声明由引擎转换；

- 观察类插件异常统一由引擎发射 `echo_error`（格式见 §3.5），插件不得直接调用 `HitlEventEmitter` / `session.fireEvent`。

---

## 12. 必须守住的不变量与风险

在 [framework.md](./framework.md) §13 不变式基础上，补充插件化相关约束：

1. **安全门不可被插件放宽**：中断检查、限额检查、审批门由引擎固定执行；插件只能收紧（如额外要求审批、拒绝工具、拦截消息），不能绕过或放宽。
2. **`assistant(tool_calls)` 与 `tool` 消息配对**：压缩策略、消息过滤、工具调用 around
   都不得破坏配对；工具异常的占位 `ToolMessage` 必须生成。
3. **KV Cache 系统提示词顺序**：插件按槽位声明提示词，不允许直接 `add(0, ...)` 抢占顺序。
4. **`historyList + messageList` 完整历史**：压缩决策由引擎应用并统一归档，插件不直接替换历史列表。
5. **单飞与队列语义**：插件回调不得在会话锁内调用 `append` / `resume` 等驱动入口，避免自锁与重入。
6. **快照序列化边界**：插件实例与解析出的管线均为运行时接线（`transient`），会话内插件状态写入 `extensions` / `cache`。
7. **顺序确定性**：统一 `(阶段, order, 注册顺序)`，不依赖容器 `getBeans` 的返回顺序。
8. **异常分级**：观察类隔离；变换 / 决策类默认 fail-fast，`failOpen` 仅用于显式降级的插件。
9. **事件顺序与序号**：事件只由引擎统一发射，插件不得直接调用 `HitlEventEmitter` / `session.fireEvent`。
10. **不引入三方依赖**：插件机制仍只使用 `java.*` / `javax.*` / `i2f.*` / `lombok.*`。
11. **插件异常可追踪**：观察类异常以 `echo_error` 隔离上报（包含插件名、action、异常类与消息）；变换/决策类异常进入 `error`
    状态并保留 `errorMessage`；`failOpen` 仅用于显式容错的插件。
12. **旧 API 行为不漂移**：旧适配器保留原有顺序与动态读取语义（审批策略 order=0、提示词与工具拦截
    order=`Integer.MAX_VALUE`）。

---

## 13. 接口草图

```java
// 插件标识
public interface HitlAgentPlugin {
    default String name() {
        return getClass().getName();
    }

    default int order() {
        return 0;
    }

    default boolean enabled(HitlAgentSession session) {
        return true;
    }

    default boolean failOpen() {
        return false;
    }
}

// 插件注册表接口与实现
public interface IHitlPluginRegistry {
    List<HitlAgentPlugin> plugins();
    default <T extends HitlAgentPlugin> List<T> pluginsOf(Class<T> type) { ... }
    default HitlAgentPlugin pluginOfName(String name) { ... }
    default boolean contains(HitlAgentPlugin plugin) { ... }
    default boolean isEmpty() { ... }
    default boolean enabled(HitlAgentPlugin plugin, HitlAgentSession session) { ... }
    static HitlPluginRegistry of(Collection<? extends HitlAgentPlugin> plugins) { ... }
    static HitlPluginRegistry of(HitlAgentPlugin... plugins) { ... }
    static ContextHitlPluginRegistry of(IContext context) { ... }
    static HitlPluginRegistry merge(IHitlPluginRegistry... registries) { ... } // 同名后者覆盖并移尾
}

// 不可变插件注册表（含 EMPTY）
public class HitlPluginRegistry implements IHitlPluginRegistry {
    public static final HitlPluginRegistry EMPTY = ...;
}

// 容器动态插件注册表
public class ContextHitlPluginRegistry implements IHitlPluginRegistry {
    protected IContext context = new ListableNamingContext();
    public ContextHitlPluginRegistry(IContext context) { ... }
}

// 提示词注入
public interface PromptContributor extends HitlAgentPlugin {
    List<PromptSection> contribute(HitlTurnContext ctx);
}

public class PromptSection {
    protected PromptSlot slot = PromptSlot.DYNAMIC_TURN;
    protected int order;
    protected String content;
    protected String eventType = HitlAgentEventType.ECHO_SYSTEM_INJECT;
    public static PromptSection of(PromptSlot slot, String content) { ... }
    public static PromptSection of(PromptSlot slot, int order, String content, String eventType) { ... }
}

// 消息管理 / 消息阶段
public interface MessageLifecycleHook extends HitlAgentPlugin {
    default void onMessage(HitlMessageStage stage, HitlTurnContext ctx, HitlMessage msg) {
    }
}

public interface MessageCodec extends HitlAgentPlugin {
    String type();

    AiMessage toAiMessage(HitlMessage msg);

    default HitlMessage fromAiMessage(AiMessage msg) {
        return null;
    }

    default HitlMessage copy(HitlMessage msg) {
        return msg == null ? null : msg.copy();
    }
}

// 消息压缩
public interface HistoryCompressPolicy extends HitlAgentPlugin {
    CompressDecision decide(HitlTurnContext ctx, List<HitlMessage> history);
}

public interface SummaryGenerator extends HitlAgentPlugin {
    HitlMessage generate(HitlTurnContext ctx);
}

// 模型调用前后 / around
public interface ModelCallHook extends HitlAgentPlugin {
    default AiModel resolveModel(HitlTurnContext ctx, AiModel origin) {
        return origin;
    }

    default AiRequest beforeModel(HitlTurnContext ctx, AiRequest req) {
        return req;
    }

    default void onChunk(HitlTurnContext ctx, AssistantMessageChunk chunk) {
    }

    default AssistantMessage afterModel(HitlTurnContext ctx, AiRequest req, AssistantMessage resp) {
        return resp;
    }
}

public interface ModelCallAround extends HitlAgentPlugin {
    AssistantMessage invoke(HitlTurnContext ctx, AiRequest req, ModelCallChain next) throws Throwable;
}

// 工具裁剪 / 调用 around
public interface ToolFilter extends HitlAgentPlugin {
    default List<ToolDefinition> filter(HitlTurnContext ctx, List<ToolDefinition> tools) {
        return tools;
    }

    default Set<String> protectedToolNames(HitlTurnContext ctx) {
        return Collections.emptySet();
    }
}

public interface ToolContributor extends HitlAgentPlugin {
    List<ToolDefinition> contributeTools(HitlTurnContext ctx);
}

public interface ToolCallAround extends HitlAgentPlugin {
    Object callTool(HitlTurnContext ctx, ToolBaseCallRequest request,
                    ToolManagerContract manager, ToolCallChain next) throws Throwable;
}

// 审批
public interface ApprovalPolicy extends HitlAgentPlugin {
    boolean needApproval(HitlTurnContext ctx, ToolCallRequest call, ToolDefinition def);
}

// 运行期上下文扩展
public interface HitlRuntimeContext {
    // ... 现有方法 ...
    default HitlPluginRegistry plugins() {
        return HitlPluginRegistry.EMPTY;
    }
}
```

---

## 14. 分阶段落地计划

### 阶段一：抽象与内置插件迁移（行为不变）——已完成

1. 新增 `plugin` 包：`HitlAgentPlugin`、`HitlPluginRegistry`、`HitlPipeline`、`HitlTurnContext`、能力接口与阶段枚举；
2. 将 `HitlContextInjector` / `HitlHistoryCompactor` / `HitlToolCallExecutor` / `HitlModelInvoker`
   的核心逻辑迁移为内置插件（最低优先级），旧组件类保留并委托；
3. `HitlPromptInjector` / `HitlToolCallInterceptor` / `HitlToolCallApprovalStrategy` 适配为插件，旧 API 保持可用；
4. 引擎按 `HitlPipeline` 调用各阶段；提示词与工具阶段已按新顺序执行（槽位正序提示词事件先于工具阶段：
   `echo_dynamic_tool → echo_skill → echo_system_inject → definition_tool × N`，之后在工具调用完成、模型调用前一步发射
   `echo_lru_tools`，与改造前 `definition_tool → echo_dynamic_tool → ...` 不同，详见 [framework.md](./framework.md) §9）；
5. 回归验证：使用 [plan.md](./plan.md) §10 的独立测试工程执行 `chat` / `structure` / `persist` / `stream` / `gui`
   ，事件序列与行为与改造前一致。

### 阶段二：管道语义完善——已完成

1. `PromptSlot` 统一装配系统提示词前缀，替换各注入点的 `add(0, ...)`；
2. `ModelCallChain`（around 重试 / 降级 / 短路）与 `onChunk` 流式钩子；
3. `ToolFilter` 链与引擎保护名单兜底，拆分 LRU / 推荐逻辑；
4. `HistoryCompressPolicy` + `CompressDecision` 引擎统一应用与归档。

### 阶段三：容器装配接入——已完成

1. `HitlRuntimeContext.plugins()` 增加默认方法；
2. `ContextHitlRuntimeContext` 从 `IContext.getBeans(HitlAgentPlugin.class)` 解析插件；
3. `DelegatingHitlRuntimeContext` 增加 `withPlugins`；
4. Agent / Session 编程式插件入口与合并优先级落地；
5. 补充对应单元测试（假 `AiModel` + 假 `ToolManager`，无网络依赖）。

---

## 15. 待定事项

- 相同 `name()` 插件的“覆盖”与“追加”策略是否需要按能力接口区分（当前为统一覆盖并移尾，无追加配置）；
- `failOpen` 降级是否需要额外的控制面开关或专用事件载荷（当前仅在 `failOpen=true` 时静默忽略该插件，不发射事件）；
- 是否需要插件级的配置对象（替代 `HitlAgentContext` 持续膨胀的布尔开关）；
- 压缩决策的 `pauseAfter` 目前为预留字段（未生效），是否需要支持按策略暂停 `summary_done`；
- 压缩是否需要 token 维度触发器（当前仅轮次维度 `maxHistoryCount`）；
- 插件诊断信息（命中 / 跳过 / 耗时）是否需要汇总事件或日志字段。

（已落地：`ToolContributor` 独立工具源、`failOpen` 异常分级与 `echo_error` 上报格式、`PromptSlot` 正序装配、
`MessageCodec` 扩展类型、`ModelCallAround` / `ToolCallAround` 环绕链、容器/Agent/Session 合并优先级与管线快照重建。）

---

## 16. 实施与验证记录

### 16.1 落地文件

- 新增 `plugin` 包，按功用拆分子包且接口实现分离（接口与数据模型在功能子包，实现放对应 `impl` 子包）：
    -
    根包（核心骨架）：`HitlAgentPlugin`、`IHitlPluginRegistry`、`HitlPluginRegistry`、`HitlPipeline`、`HitlTurnContext`、`HitlPluginSupport`；
    - `plugin.registry`：`ContextHitlPluginRegistry`（基于 `IContext` 的动态注册表实现）；
    - `plugin.prompt`：`PromptContributor`、`PromptSection`、`PromptSlot`；
      `plugin.prompt.impl`：`DynamicToolPromptContributor`（`builtin:prompt:dynamic-tool-loader`, 100）、
      `SkillListPromptContributor`（`builtin:prompt:skill-list`, 200）、
      `SkillRecommendPromptContributor`（`builtin:prompt:skill-recommend`, 300）、
      `PositiveRagPromptContributor`（`builtin:prompt:positive-rag`, 400）、
      `PromptInjectorPluginAdapter`（`adapter:prompt-injector`, `Integer.MAX_VALUE`）；
    - `plugin.message`：`HitlMessageStage`、`MessageLifecycleHook`、`MessageCodec`；
    - `plugin.model`：`ModelCallHook`、`ModelCallAround`、`ModelCallChain`；
    - `plugin.tool`：`ToolFilter`、`ToolContributor`、`ToolCallAround`、`ToolCallChain`；
      `plugin.tool.impl`：`LruToolFilter`（`builtin:tool:lru-filter`, 1000）、
      `ToolCallInterceptorPluginAdapter`（`adapter:tool-call-interceptor`, `Integer.MAX_VALUE`，位于 tool around 最内层）；
    - `plugin.compress`：`HistoryCompressPolicy`、`CompressDecision`、`SummaryGenerator`；
      `plugin.compress.impl`：`DefaultHistoryCompressPolicy`（`builtin:compress:default`, 1000）；
    - `plugin.approval`：`ApprovalPolicy`；
      `plugin.approval.impl`：`ApprovalStrategyPluginAdapter`（`adapter:approval-strategy`, 0）；
    - `plugin.impl`：聚合入口 `HitlBuiltinPlugins`（最低优先级内置插件集合）与
      `HitlLegacyAdapterPlugins`（旧 API 适配器集合）。
- 引擎与接线改造：`HitlAgent`（薄门面，保留会话、事件与既有公共 API，插件编排委托 `internal` 支撑类）、
  `HitlAgentSession`（`plugins` / `pluginPipeline` / `pluginPipelineDirty` 运行时接线字段与编程式入口）、
  `runtime/HitlRuntimeContext`（`plugins()` 默认方法）、`ContextHitlRuntimeContext`（从 `IContext` 收集插件 Bean）、
  `DefaultHitlRuntimeContext`（`plugins` 字段）、`DelegatingHitlRuntimeContext`（`withPlugins` 与合并视图）、
  `internal/*`（`HitlPluginCoordinator` 管线构建/提示词槽位/消息阶段/压缩应用、
  `HitlPluginInvoker` 模型与工具调用链编排、`HitlStructureResultSupport` 结构化结果回传、
  `HitlSessionSupport` 会话运行时与消息队列；`HitlContextInjector` / `HitlHistoryCompactor` /
  `HitlModelInvoker` / `HitlToolCallExecutor` 保留类与静态入口并委托新实现）。
- 单元测试（plain main 风格，假 `AiModel` / `ToolManager` / `StreamAiModel`，无网络依赖，位于
  `i2f-jdk/i2f-ai-std/src/test/java/i2f/ai/std/agent/plugin/`）：`HitlPluginMechanismTest`（注册表与管线、
  提示词/工具/模型/工具调用 around 等前 10 组用例）、`HitlPluginMessageMechanismTest`（消息阶段、压缩、审批、
  编解码、合并优先级与异常分级后 7 组用例）、`HitlPluginTestSupport`（断言辅助与测试夹具）。

### 16.2 合并优先级与关键语义

- 管线合并顺序（低 → 高）：内置默认插件 → 旧 API 适配器 → 容器 `runtime.plugins()` → Agent 级 `agent.plugins` → Session
  级 `session.plugins`；
  同名插件后者覆盖并移至尾部，组内按 `(order, 注册顺序)` 稳定排序。
- 异常分级：观察类（消息阶段钩子、`onChunk`）异常隔离并发射 `echo_error`；
  变换/决策类默认 fail-fast（进入 `error` 状态），`failOpen=true` 时降级忽略继续执行。
- 提示词槽位顺序：`STABLE_SYSTEM` → `TOOL_DYNAMIC` → `SKILL_LIST` → `SKILL_RECOMMEND` → `RAG_POSITIVE` → `DYNAMIC_TURN`，
  逐段按 `PromptSection.eventType` 回显（默认 `echo_system_inject`）。
- 压缩：取首个 `triggered` 决策，引擎统一执行配对修复、深拷贝归档（逐个 `HISTORY_ARCHIVED`）后再 `HISTORY_COMPRESSED`。

### 16.3 验证记录

- 编译：JDK8（`JAVA_HOME=C:\Java\jdk1.8.0_201`）离线执行
  `mvn -o -pl i2f-jdk/i2f-ai-std -am -DskipTests install` 与
  `mvn -f i2f-tools/i2f-tools-hitl-test/pom.xml -o -DskipTests package` 均 BUILD SUCCESS。
- 独立测试工程真实模型冒烟回归（`i2f-tools/i2f-tools-hitl-test`）：
  `chat`（两轮
  finish，首轮事件序列
  `echo_dynamic_tool → echo_skill → echo_system_inject → definition_tool... → echo_lru_tools → echo_progress(模型推理中...) → assistant → echo_progress → action_run_status(finish)`，
  `echo_lru_tools` 位于模型调用前一步）、
  `structure`、`persist`（输出 `persist regression PASS`）、`stream`（`deltaCount=27 stepHistory=[think, content]`）均退出码
  0；
  `gui` 仅编译验证未运行。
- 插件机制单元测试：`HitlPluginMechanismTest` 运行输出 `ALL PASS: 18 assertions groups` 与
  `HitlPluginMechanismTest PASS`（退出码 0），覆盖：注册表合并/覆盖/稳定排序、`ContextHitlPluginRegistry`
  动态查询/排序/按名查找/类型过滤与 `merge` 快照语义、管线快照与内置插件、
  提示词槽位与事件、模型钩子路由/归约与流式 `onChunk` 隔离、模型 around 链/短路/重试、
  工具过滤链与保护名单、工具调用 around 与旧拦截器最内层顺序、消息阶段钩子隔离、
  压缩决策与归档、默认压缩策略、审批策略与旧策略回退、自定义消息编解码、
  容器/Agent/Session 插件合并优先级、fail-fast 与 failOpen 异常分级。
- 包拆分后回归：清理 `i2f-ai-std`
  旧包编译产物后重新编译（`mvn -B -ntp -o -q -pl i2f-jdk/i2f-ai-std -am -DskipTests compile`）退出码 0，
  `HitlPluginMechanismTest` 重新编译并运行输出 `ALL PASS: 17 assertions groups` 与 `HitlPluginMechanismTest PASS`（退出码
  0）。
- 规范检查与修正：排查 `i2f.ai.std.agent` 下全部 73 个源码文件，确认 `package` 与目录路径一致（已清理迁移遗留的旧路径重复文件）；
  `HitlAgent` 由 1852 行缩减到 975 行、所有方法均不超过 100 行，测试拆分为 3 个文件且均不超过 1000 行；
  修正 `HitlPluginSupport.isEnabled` 冗余分支、`HitlPluginRegistry.enabled` 空值语义、`LruToolFilter` 魔法值抽常量与
  `embeddingCache` 提到循环外、`DefaultHistoryCompressPolicy` 与 `PositiveRagPromptContributor` 空值安全、
  测试类未使用导入；`if/for/while` 均带语句块。修正后重新编译（`javac` 退出码 0）并运行测试输出
  `ALL PASS: 17 assertions groups` 与 `HitlPluginMechanismTest PASS`（退出码 0）。
- 备注：`i2f-tools/i2f-tools-hitl-test` 的 `TestAgent.java` 同时修正了三处既有漂移导入
  （`i2f.springboot.ops.openai.tool.impl.*` → `i2f.springboot.ops.ai.tools.*`）以便测试工程编译。
