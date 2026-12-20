# HitlAgent 通用 Agent 底座 —— 插件化改造方案（plugin）

> 状态：已实施（阶段一/二/三均已落地，实施与验证记录见 §16）
> 所在模块：`i2f-jdk/i2f-ai-std`，包路径：`i2f.ai.std.agent.hitl`
> 关联文档：[framework.md](./framework.md)（框架设计）、[plan.md](./plan.md)（需求与设计）、[quickstart.md](./quickstart.md)
> （快速上手）、[todo.md](./todo.md)（待办清单）
> 依赖边界：仅使用 JDK 与 `i2f-jdk` 模块内既有能力（含 `i2f.context.std.IContext`），不引入三方依赖。

---

## 1. 背景与现状

### 1.1 现有流程骨架

当前 `HitlAgent` 的流程顺序是固定写死在引擎与 `internal/*` 协作组件里的：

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
}
```

- 一个插件类可同时实现多个能力接口，每个能力接口只对应一个扩展点，全部提供默认实现。
- `order` 只决定同阶段内顺序，跨阶段顺序由引擎骨架决定。
- 相同 `name()` 的插件按合并优先级后者覆盖前者（见 §10）。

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

- 同一阶段内所有插件实例按 `order` 升序、`order` 相同按注册顺序稳定排序；
- 插件集合确定后生成**不可变快照** `HitlPipeline`，单轮推理过程中不再变化；
- `enabled(session)` 在每轮/每次触发前判定，返回 `false` 直接跳过；
- 修改 `HitlAgentContext` 的旧开关等价于控制内置插件的 `enabled` 判断。

### 3.4 每轮上下文 `HitlTurnContext`

每轮推理创建一次，作为所有回调的参数载体（不进入 Session 快照）：

| 字段             | 说明                                                          |
|----------------|-------------------------------------------------------------|
| `session`      | 当前会话数据面                                                     |
| `agentContext` | 控制面配置                                                       |
| `runtime`      | 本轮生效的 `HitlRuntimeContext`（`agent.resolveRuntime(session)`） |
| `modelReq`     | 本轮模型请求 `AiRequest`                                          |
| `turnIndex`    | 本轮推理序号（对应 `currentInferCount`）                              |
| `extensions`   | 本轮临时扩展数据（Map，不持久化）                                          |

### 3.5 组合语义与异常分级

| 类别                                                                           | 语义                     | 异常处理                                                 |
|------------------------------------------------------------------------------|------------------------|------------------------------------------------------|
| 观察类（如 `MessageLifecycleHook` 的 after 回调、初始化回调）                               | 顺序调用，不可改变流程            | 隔离并发射 `echo_error` 或日志，不影响流程（仿照 `fireEvent` 对消费者的隔离） |
| 变换类（`PromptContributor`、`ModelCallHook.beforeModel/afterModel`、`ToolFilter`） | 按序归约：每个插件接收前一个结果并返回新结果 | 默认 fail-fast 进入 `error` 状态；插件元数据可声明 `failOpen` 降级为忽略 |
| 决策类（`HistoryCompressPolicy`、审批）                                              | 各插件给出决策，引擎裁决并统一应用      | 同上                                                   |
| around 链（`ModelCallAround`、`ToolCallAround`）                                 | 责任链包裹，终点是引擎默认实现        | 异常向上抛出，由引擎统一生成错误占位/状态                                |

`HitlAgentPlugin` 可增加 `default boolean failOpen() { return false; }` 声明变换/决策类异常是否降级。

---

## 4. 扩展点总览（与现有流程的映射）

| 现有流程位置                                                                         | 改造后的插件扩展点                                    | 内置默认实现（原组件迁移）                      |
|--------------------------------------------------------------------------------|----------------------------------------------|------------------------------------|
| `HitlContextInjector.injectPrompt`                                             | `PromptContributor`（`DYNAMIC_TURN` 槽位）       | `HitlPromptInjector` 适配器           |
| `HitlContextInjector.injectSkills / injectTools / injectPositiveRag`           | `PromptContributor` + `ToolFilter`           | 技能插件、工具插件、主动 RAG 插件                |
| `inferRound` 消息转换、`drainPendingMessages`、写历史                                   | `MessageLifecycleHook`（各阶段）                  | 无默认插件（引擎直接完成）                      |
| `HitlHistoryCompactor.recycleToolMessage`                                      | `MessageLifecycleHook`（回收阶段）或独立压缩前置策略        | 内置回收插件                             |
| `HitlHistoryCompactor.truncateOrCompressMessageList` / `resolvedSummaryResult` | `HistoryCompressPolicy` + `SummaryGenerator` | 内置截断策略 / 总结策略                      |
| `HitlModelInvoker.invoke`                                                      | `ModelCallHook` + `ModelCallAround`          | 内置模型调用终点（`generate` / `stream` 合并） |
| `HitlContextInjector.filterTools` / `isFixedTool`                              | `ToolFilter` + 保护名单                          | 内置 LRU 过滤插件                        |
| `HitlToolCallExecutor` 的 `callTool` 调用点                                        | `ToolCallAround`                             | `HitlToolCallInterceptor` 适配器      |
| `onToolCallsApproval`                                                          | `ApprovalPolicy`                             | `HitlToolCallApprovalStrategy` 适配器 |
| `HitlMessage.toAiMessage`                                                      | `MessageCodec`                               | 内置 5 种标准类型转换器                      |

---

## 5. 提示词注入插件

### 5.1 槽位定义

现有 `HitlContextInjector` 通过调用顺序 + `add(0, ...)` 逆序前置注入，最终 `modelReq.messageList` 中的系统消息从列表头到对话消息的顺序为：

1. 动态工具提示（`DynamicToolLoaderTools.SYSTEM_PROMPT`，`echo_dynamic_tool`）
2. 技能清单（`echo_skill`）
3. 技能推荐（`echo_system_inject`）
4. 主动 RAG 检索结果（`echo_system_inject`）
5. 外部额外提示词（`HitlPromptInjector`，`echo_system_inject`）

这条顺序对应 KV Cache 不变量：**越稳定的内容越靠前，越动态的内容越靠近对话消息**。插件化后*
*禁止插件直接操作 `modelReq.messageList` 的头部位置**，改为声明槽位：

```java
public enum PromptSlot {
    STABLE_SYSTEM,      // 稳定系统提示词（最靠近列表头）
    TOOL_DYNAMIC,       // 动态工具加载提示
    SKILL_LIST,         // 技能清单
    SKILL_RECOMMEND,    // 技能推荐
    RAG_POSITIVE,       // 主动 RAG 结果
    DYNAMIC_TURN        // 外部/每轮动态提示词（最靠近对话消息）
}

public interface PromptContributor extends HitlAgentPlugin {
    List<PromptSection> contribute(HitlTurnContext ctx);
}

// PromptSection: slot, order, content, eventType（决定回显事件类型，见 5.2）
```

### 5.2 装配与事件

- 引擎收集全部 `PromptContributor` 的 `PromptSection`，按 `(slot.ordinal(), order, 注册顺序)`
  稳定排序后，统一重建 `modelReq` 的系统消息前缀，再拼接历史消息；
- 仍保持 `enableMergeTopSystemMessage` 的合并置顶逻辑不变（在槽位装配之后）；
- 回显事件仍由引擎统一发射：`PromptSection` 声明事件类型（`echo_system_inject` / `echo_skill` / `echo_dynamic_tool`
  ），不声明时默认 `echo_system_inject`；
- 注入内容仍是临时消息，**不写入** `session.messageList`。

---

## 6. 消息管理与消息阶段插件

### 6.1 阶段枚举

`HitlMessageStage` 由引擎定义并在固定位置触发（不开放自定义字符串阶段）：

| 阶段                     | 触发时机                                                | 当前消息         | 可做操作                      |
|------------------------|-----------------------------------------------------|--------------|---------------------------|
| `APPEND_ENQUEUED`      | `append` 入队后                                        | 入队消息         | 准入 / 规范化（仅观察与拒绝）          |
| `INTERJECT_DELIVERED`  | `drainPendingMessages` 投递时（`echo_interject` 之后写入历史） | 投递消息         | 观察 / 脱敏 / 拦截不投递           |
| `HISTORY_READY`        | 每轮 `inferRound` 消息转换前                               | 历史消息         | 观察 / 跳过 / 变换为 `AiMessage` |
| `ASSISTANT_RECEIVED`   | 模型返回并写入历史时                                          | assistant 消息 | 观察 / 变换                   |
| `TOOL_REQUESTS_PARSED` | assistant 携带 `tool_calls` 进入审批判定前                   | assistant 消息 | 观察 / 改写调用列表（需谨慎）          |
| `TOOL_RESULT_APPENDED` | 工具结果回填历史时                                           | tool 消息      | 观察 / 变换                   |
| `HISTORY_COMPRESSED`   | 压缩 / 截断 / 总结替换历史后                                   | 保留后的历史       | 观察                        |
| `HISTORY_ARCHIVED`     | 被丢弃消息归档到 `historyList` 后                            | 归档消息         | 观察                        |
| `SUMMARY_RESOLVED`     | 总结结果重组历史后                                           | 重组后的历史       | 观察                        |
| `TURN_FINISHED`        | 单轮末尾清理前                                             | —            | 观察                        |

```java
public interface MessageLifecycleHook extends HitlAgentPlugin {
    default void onMessage(HitlMessageStage stage, HitlTurnContext ctx, HitlMessage msg) {
    }
    // 需要变换或准入决策的插件实现带返回值的细化方法（如 MessageFilter / MessageTransformer），
    // 基本原则：引擎负责最终写入与配对修复，插件不直接修改 session.messageList 结构
}
```

### 6.2 扩展消息类型

`HitlMessage.Type` 是开放字符串，但 `HitlMessage.toAiMessage()` 目前只识别 `user / assistant / system / tool / summary`
，其余类型在 `inferRound` 会被跳过。插件若要引入新消息类型，需同时提供：

```java
public interface MessageCodec {
    String type();                       // 扩展消息类型常量

    AiMessage toAiMessage(HitlMessage msg);

    HitlMessage fromAiMessage(AiMessage msg); // 可返回 null 表示不处理

    HitlMessage copy(HitlMessage msg);        // 用于 historyList 归档深拷贝
}
```

引擎在转换与归档时优先查插件注册的 `MessageCodec`，未命中再走内置逻辑。

### 6.3 持久化约定

- 插件状态不放在插件字段里（插件实例跨会话共享），统一写入 `session.extensions`（随快照保存）或 `session.cache`
  （仅内存，transient）；
- `HitlAgentSession` 中与插件相关的运行时接线字段（如解析后的管线/插件列表）必须与 `runtimeContext`、`promptInjector`
  一致，标记 `transient` + Lombok `@EqualsAndHashCode.Exclude @ToString.Exclude`；
- 快照恢复后，不随快照恢复的插件由使用方重新装配（与现有控制面接口字段一致）。

---

## 7. 消息压缩插件

### 7.1 决策与应用分离

把 `HitlHistoryCompactor` 的“如何触发 / 保留哪些 / 如何总结”抽象为策略，**插件只产出决策，引擎统一应用**
，避免插件直接替换 `session.messageList` 破坏约束：

```java
public interface HistoryCompressPolicy extends HitlAgentPlugin {
    CompressDecision decide(HitlTurnContext ctx, List<HitlMessage> history);
}

// CompressDecision:
//   triggered         是否触发压缩（false 表示策略不命中）
//   keepRange / kept  保留的消息（索引/对象）
//   summaryMessage    需要追加的 summary 消息（如总结轮）
//   pauseAfter        是否在总结完成后暂停 summary_done
//   reason            诊断信息（可选事件载荷）
```

引擎收到决策后统一执行：

1. `trimHeadUnpairedToolCalls` 等配对修复；
2. 保留第一条 system、第一条 user、最后一条 user 的固定规则（默认策略内决定，引擎校验配对）；
3. `archiveDiscardedHistory`：丢弃消息深拷贝追加到 `session.historyList`（受 `enableKeepHistoryList` 控制）；
4. 替换 `session.messageList`；
5. 发射阶段钩子与既有事件。

### 7.2 内置默认策略

- 原 `truncateOrCompressMessageList`（截断模式 / 总结模式）转为两个内置策略（`order` 靠后，仅当没有自定义策略命中时生效）；
- `enableTruncateHistory` / `enableSummaryHistory` / `maxHistoryCount` 仅控制内置策略；
- `ref://` 回收不属于替换历史列表的压缩，可保留在 `HitlHistoryCompactor` 中作为 `RECYCLE_TOOL_MESSAGE`
  阶段的内置步骤，也可作为独立插件挂在该阶段；
- `resolvedSummaryResult` 的总结结果重组仍由引擎在内置总结流程中完成，自定义 `SummaryGenerator` 只影响摘要提示词或摘要来源。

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

执行顺序：

```
resolveModel（路由，如按任务/会话选择不同 AiModel）
→ beforeModel（改写消息、工具、参数）
→ ModelCallAround 链（重试 / 降级 / 缓存 / 短路），终点为内置调用
→ 流式：每个增量分片触发 onChunk → 发送 echo_assistant_delta
→ afterModel（响应清洗、补充字段、用量统计）
```

### 8.2 约束

- **流式兼容**：`StreamAiModel` 走流式时 `onChunk` 在分片合并前触发；`afterModel` 只作用于合并后的完整 `AssistantMessage`
  。未实现 `onChunk` 的插件在流式模式下自然被跳过；
- **短路返回**：`ModelCallAround` 短路返回的 `AssistantMessage` 必须走后续统一路径（写入 `modelReq`
  与 `session.messageList`、发射 `assistant` / `request_tool` 事件），不允许绕过；
- **`afterModel` 修改工具调用**：若 `afterModel` 新增或修改 `tool_calls`
  ，后续审批与执行流程按修改后的结果进行，引擎需重新读取 `resp.getToolCallRequestList()`；
- **空结果**：模型返回 `null` 仍按现有逻辑抛 `IllegalStateException`（进入 `error` 状态）；
- **回显事件**：`echo_assistant_delta`、`assistant`、`request_tool`
  仍由引擎在固定位置发射，插件不直接调用 `HitlEventEmitter`；
- `enableEchoRequestPayload` 的 `echo_request_payload` 位于 `beforeModel` 之后、实际调用之前。

---

## 9. 工具裁剪与调用拦截插件

### 9.1 工具提供与裁剪链

拆分现有 `HitlContextInjector.filterTools` 的混合逻辑为三层：

```
工具源：ToolManager.listTools() + 插件 ToolContributor
→ ToolFilter 链（顺序归约）：权限裁剪 / 标签裁剪 / LRU / 语义推荐 / 排序
→ 引擎叠加保护名单（框架固定工具：动态加载、技能、RAG、回收工具）
→ 发射 DEFINITION_TOOL / ECHO_LRU_TOOLS 事件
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
```

- 保护名单由引擎做最终保底，插件裁剪不会误伤框架固定工具（对应现有 `isFixedTool` 名称后缀规则）；
- 现有 LRU 逻辑作为内置插件实现，读取 `HitlAgentContext`
  的 `enableLruTools / maxLruToolsCount / enableLruToolRecommend / lruToolRecommendCount`；
- `ToolFilter` 只影响本轮暴露给模型的工具列表，`session.toolList` 快照记录裁剪后的结果（不含结构化临时工具）。

### 9.2 工具调用 around

```java
public interface ToolCallAround extends HitlAgentPlugin {
    Object callTool(HitlTurnContext ctx, ToolBaseCallRequest request,
                    ToolManagerContract manager, ToolCallChain next) throws Throwable;
}
```

- 内置终点是 `manager.callTool(request)`，链路自外向内包裹；
- 现有 `HitlToolCallInterceptor` 通过适配器转为 `ToolCallAround`，优先级排在自定义 around 之后（保持旧行为）；
- 审批拒绝、单工具限额 / 同参数失败熔断、预执行结果、结构化临时工具等判定仍由 `HitlToolCallExecutor` 在进入调用链之前完成，插件不可绕过；
- 异常仍按现有规则生成错误占位 `ToolMessage` 并计入同参数失败计数。

---

## 10. 与 IContext / HitlRuntimeContext 的集成

### 10.1 解析入口

`HitlRuntimeContext` 增加插件解析方法，保持“全部为无参获取方法”的风格：

```java
public interface HitlRuntimeContext {
    // ... 现有 7 项依赖 ...
    default HitlPluginRegistry plugins() {
        return HitlPluginRegistry.EMPTY;
    }
}
```

- `ContextHitlRuntimeContext.plugins()`：从 `IContext.getBeans(HitlAgentPlugin.class)`
  解析全部插件，构造 `HitlPluginRegistry`；
- `DefaultHitlRuntimeContext.plugins()`：默认返回空注册表（Agent / Session 可编程式追加）；
- `DelegatingHitlRuntimeContext` 增加 `withPlugins(...)` 与 `plugins()`：返回“父插件 + 子追加”的合并视图；
- `HitlAgent` / `HitlAgentSession` 提供编程式入口（如 `agent.plugins(...)`、`session.plugins(...)`），不改变现有 `@Data`
  访问器风格。

### 10.2 合并优先级

插件来源从低到高：

```
内置默认插件（原 internal/* 组件迁移，固定最低优先级）
→ IContext 容器插件（getBeans(HitlAgentPlugin.class)）
→ Agent 级编程式插件
→ Session 级编程式插件（会话覆盖，通常位于 DelegatingHitlRuntimeContext 中）
```

合并规则：

- 按能力接口分组，组内按 `(order, 注册顺序)` 稳定排序；
- `name()` 相同的插件默认**后者覆盖前者**（高优先级替换低优先级），也可通过 `HitlPluginRegistry` 配置为追加；覆盖语义在各阶段生效；
- 合并结果生成不可变 `HitlPipeline`，在 `ensureRuntime` / 会话创建与每次驱动前检查是否需要重建。

### 10.3 容器接入示例

- Spring 环境：`HitlRuntimeContext` Bean 为 `new ContextHitlRuntimeContext(new SpringContext(applicationContext))`，插件声明为
  Spring Bean 即可被 `getBeans(HitlAgentPlugin.class)` 收集，`AiAgentAutoConfiguration` 无需改动；
- 非 Spring：使用 `ListableNamingContext` 注册插件实例，或直接调用 Agent / Session 的编程式入口。

---

## 11. 引擎改造与兼容策略

### 11.1 `HitlPipeline`

- 在 `ensureRuntime` / 会话创建时解析出生效的 `HitlPipeline`（各阶段排序后的不可变插件列表），`inferRound` 只按骨架调用对应阶段；
- `HitlPipeline` 属于运行时接线，不参与 Session 快照（与 `runtimeContext` 同级别处理）。

### 11.2 内置插件与旧 API 适配

| 旧 API                                                                                        | 适配方式                                                                                                     |
|----------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------|
| `session.promptInjector(...)`                                                                | 适配为 `PromptContributor`（`DYNAMIC_TURN` 槽位），`order` 保持原位置                                                 |
| `ctx.toolCallInterceptor`                                                                    | 适配为 `ToolCallAround`                                                                                     |
| `ctx.toolCallApprovalStrategy`                                                               | 适配为 `ApprovalPolicy`                                                                                     |
| `ctx` 的全部开关                                                                                  | 由内置默认插件读取，保持行为不变                                                                                         |
| `HitlContextInjector` / `HitlHistoryCompactor` / `HitlToolCallExecutor` / `HitlModelInvoker` | 保留类与公开静态方法（如 `findLastStdMessage`、`isStdType`、`makeStructureResultTool` 等调用方使用的入口），内部逻辑迁移到内置插件，原方法委托到新实现 |

### 11.3 线程模型与事件归属

- 阶段钩子与模型调用钩子在驱动线程执行（持有单飞锁）；工具调用 around 在 `toolPool` 线程执行；
- 接口文档需明确线程归属，插件内不得长时间阻塞（避免会话长期占用）；
-

回显与控制事件统一由引擎发射（`echo_progress` / `assistant` / `request_tool` / `echo_tool` / `tool` / `definition_tool` / `echo_lru_tools` / `echo_recycle_map` / `action_*`
），保证事件顺序与 `eventSeq` 一致；插件反馈通过返回值或 `PromptSection` 事件声明由引擎转换。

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

// 提示词注入
public interface PromptContributor extends HitlAgentPlugin {
    List<PromptSection> contribute(HitlTurnContext ctx);
}

// 消息管理 / 消息阶段
public interface MessageLifecycleHook extends HitlAgentPlugin {
    default void onMessage(HitlMessageStage stage, HitlTurnContext ctx, HitlMessage msg) {
    }
}

public interface MessageCodec {
    String type();

    AiMessage toAiMessage(HitlMessage msg);

    HitlMessage fromAiMessage(AiMessage msg);

    HitlMessage copy(HitlMessage msg);
}

// 消息压缩
public interface HistoryCompressPolicy extends HitlAgentPlugin {
    CompressDecision decide(HitlTurnContext ctx, List<HitlMessage> history);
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

public interface ToolCallAround extends HitlAgentPlugin {
    Object callTool(HitlTurnContext ctx, ToolBaseCallRequest request,
                    ToolManagerContract manager, ToolCallChain next) throws Throwable;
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
4. 引擎按 `HitlPipeline` 调用各阶段，事件发射顺序与现有完全一致；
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

- 相同 `name()` 插件的“覆盖”与“追加”策略是否需要按能力接口区分；
- `failOpen` 降级是否需要额外的控制面开关与 `echo_error` 事件载荷约定；
- 是否需要插件级的配置对象（替代 `HitlAgentContext` 持续膨胀的布尔开关）；
- 是否需要 `ToolContributor` 作为独立工具源（当前仅从 `ToolManager` 取工具）；
- 压缩是否需要 token 维度触发器（当前仅轮次维度 `maxHistoryCount`）；
- 插件诊断信息（命中 / 跳过 / 耗时）是否需要汇总事件或日志字段。

---

## 16. 实施与验证记录

### 16.1 落地文件

- 新增 `plugin` 包，按功用拆分子包且接口实现分离（接口与数据模型在功能子包，实现放对应 `impl` 子包）：
    - 根包（核心骨架）：`HitlAgentPlugin`、`HitlPluginRegistry`、`HitlPipeline`、`HitlTurnContext`、`HitlPluginSupport`；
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
  `i2f-jdk/i2f-ai-std/src/test/java/i2f/ai/std/agent/hitl/plugin/`）：`HitlPluginMechanismTest`（注册表与管线、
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
  finish，事件序列 `echo_dynamic_tool → echo_skill → echo_system_inject → definition_tool... → echo_lru_tools → echo_progress → assistant → echo_progress → action_run_status(finish)`）、
  `structure`、`persist`（输出 `persist regression PASS`）、`stream`（`deltaCount=27 stepHistory=[think, content]`）均退出码
  0；
  `gui` 仅编译验证未运行。
- 插件机制单元测试：`HitlPluginMechanismTest` 运行输出 `ALL PASS: 17 assertions groups` 与
  `HitlPluginMechanismTest PASS`（退出码 0），覆盖：注册表合并/覆盖/稳定排序、管线快照与内置插件、
  提示词槽位与事件、模型钩子路由/归约与流式 `onChunk` 隔离、模型 around 链/短路/重试、
  工具过滤链与保护名单、工具调用 around 与旧拦截器最内层顺序、消息阶段钩子隔离、
  压缩决策与归档、默认压缩策略、审批策略与旧策略回退、自定义消息编解码、
  容器/Agent/Session 插件合并优先级、fail-fast 与 failOpen 异常分级。
- 包拆分后回归：清理 `i2f-ai-std`
  旧包编译产物后重新编译（`mvn -B -ntp -o -q -pl i2f-jdk/i2f-ai-std -am -DskipTests compile`）退出码 0，
  `HitlPluginMechanismTest` 重新编译并运行输出 `ALL PASS: 17 assertions groups` 与 `HitlPluginMechanismTest PASS`（退出码
  0）。
- 规范检查与修正：排查 `agent/hitl` 下全部 76 个源码文件，确认 `package` 与目录路径一致（已清理迁移遗留的旧路径重复文件）；
  `HitlAgent` 由 1852 行缩减到 980 行、所有方法均不超过 100 行，测试拆分为 3 个文件且均不超过 1000 行；
  修正 `HitlPluginSupport.isEnabled` 冗余分支、`HitlPluginRegistry.enabled` 空值语义、`LruToolFilter` 魔法值抽常量与
  `embeddingCache` 提到循环外、`DefaultHistoryCompressPolicy` 与 `PositiveRagPromptContributor` 空值安全、
  测试类未使用导入；`if/for/while` 均带语句块。修正后重新编译（`javac` 退出码 0）并运行测试输出
  `ALL PASS: 17 assertions groups` 与 `HitlPluginMechanismTest PASS`（退出码 0）。
- 备注：`i2f-tools/i2f-tools-hitl-test` 的 `TestAgent.java` 同时修正了三处既有漂移导入
  （`i2f.springboot.ops.openai.tool.impl.*` → `i2f.springboot.ops.ai.tools.*`）以便测试工程编译。
