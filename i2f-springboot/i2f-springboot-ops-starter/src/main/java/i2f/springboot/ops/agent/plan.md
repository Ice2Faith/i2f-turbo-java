# Agent 模块实施计划（基于 HitlAgent 基座）

> 目标：以 `HitlAgent` + `HttpOpenAiStreamAiModel` 为基座，实现 Agent 对话能力，遵守 ops 加密链路（SM2/SM3/SM4）。
> 所有产物（Java 代码、resources 资源、文档）均位于 `i2f.springboot.ops.agent` 包及 `assets/ops/agent` 目录下。
> 关联文档：[feature.md](./feature.md)（基座能力适配与 ops.ai 公共包复用方式）、[todo.md](./todo.md)（待办清单）。
>
> 消息与 DTO 语义：ops agent 采用基座 `AiMessage` 语义（`agent.data` 下的 `AiMessageVo`、`AiOperateDto`、
> `AiToolDefinitionDto`、`AiRequestToolMessage`、`AiEchoToolMessage`
> 等，审批等协议类型直接使用基座 `HitlToolCallApproval`），
> 协议字段为 `text`、`thinking`、`toolCallRequestList`、`usage` 等，不使用 `reasoning_content`、`tool_calls`、`tool_call_id` 等
> OpenAI 协议字段。
>
>
> 架构决策：**每次 `/stream` 请求临时创建一个 Session**，请求级模型与工具包装器通过会话级 `DelegatingHitlRuntimeContext`
> 覆盖；
> 服务端不跨请求保存会话状态，历史消息由前端全量携带重建。仅在单次请求的流式驱动期间保留临时 `AgentActiveRun` 上下文，
> 用于支持 `/interject`（运行中插话）与 `/cancel`（取消）。

---

## 1. 总体架构

### 1.1 模块划分

```
i2f/springboot/ops/agent/
├── plan.md                          // 本实施计划
├── feature.md                       // 基座能力适配 + ops.ai 公共包复用改造方式
├── todo.md                          // 待办清单
├── controller/
│   ├── AgentOpsController.java      // 统一入口：菜单、页面、模型/临时文件/标签/异步任务/SSE 对话/插话/取消
│   └── AgentTtsOpsController.java   // TTS 适配端点（复用 ops.ai TTS 能力）
├── data/
│   ├── AgentOperateDto.java         // 继承 AiOperateDto，扩展 sessionId/summaryNeedContinue/autoApprovalToolTags
│   ├── AiOperateDto.java            // 继承 ops.ai.data.BaseAiOperateDto，承载 completion/toolApprovalList/interject 等请求参数
│   ├── AiMessageVo.java             // 前端消息与事件载体（直接承载基座 AiMessage 子类）
│   ├── AiCompletionVo.java
│   ├── AiToolDefinitionDto.java
│   ├── AiRequestToolMessage.java / AiEchoToolMessage.java
│   └── AgentEventTypes.java         // 事件类型常量汇总（与基座 HitlAgentEventType 同值项直接引用基座常量）
├── service/
│   ├── AgentChatService.java        // 核心编排：/stream -> 请求级上下文 -> 种子转换 -> 驱动 -> SSE -> 清理
│   ├── AgentActiveRunRegistry.java  // 运行期注册表：sessionId -> AgentActiveRun（仅驱动期间存在）
│   ├── AgentActiveRun.java          // 一次请求的活跃运行上下文（agent/session/driverThread/writer/扩展状态）
│   ├── AgentModelFactory.java       // 根据 meta(baseUrl/apiKey)+model 构建请求级流式模型（由会话运行期上下文注入）
│   ├── AgentContextMapper.java      // AgentOperateDto -> HitlAgentContext（开关/限额/审批策略/回收/LRU）
│   └── AgentApprovalStrategy.java   // 按前端 autoApprovalToolTags / enableFullAccess 判定审批的策略
├── support/
│   ├── AgentMessageConverter.java   // 前端消息（AiMessageVo，承载基座 AiMessage）→ HitlMessage 转换，以及工具定义/请求载荷回显转换
│   ├── AgentEventBridge.java        // HitlAgent 事件 -> 前端协议事件（加密/明文信封 + attrs.type）
│   ├── SseSecureWriter.java         // SSE 安全写出（加密/明文、[DONE]、错误、连接断开保护）
│   ├── AgentToolContextAdapter.java // ToolCallContextHolder 上下文注入/采集（sessionRecordsMap/memoryBucket 等）
│   ├── AgentToolManagerWrapper.java // 包装 ToolManager：合并本地工具、按请求开关过滤与委托调用
│   ├── AgentToolResultInterceptor.java // 基座 HitlToolCallInterceptor：拦截附件/异步任务返回值
│   └── AgentPromptInjector.java     // Truth/Memories/LoopEngineering/AgentsMarkdown 等系统提示注入与回显
└── util/
    └── AgentJsonUtil.java           // 统一 JSON 转换（toJson/toPrettyJson/fromJson/readTree/toMap/readMap）
```

前端资源：

```
resources/assets/ops/agent/
├── index.html                       // 单页入口（内联脚本与样式）
├── index.css
└── role-config.json
```

三方依赖继续通过相对路径 `../lib/**` 引用，不引入 CDN。

### 1.2 与 ops.ai / ops.openai 包的关系

- 共享公共包 `i2f.springboot.ops.ai`（`data`、`async`、`tools`、`tts`、`properties`、`rag`、`util`）由 `ops.agent` 与
  `ops.openai` 共用，承载公共工具实现、异步任务、临时文件、TTS、`OpenAiOpsProperties`、`BaseAiOperateDto`/`AiMeta`、
  工具上下文 util 等能力；`agent` 包直接复用 `ops.ai`，不复制代码，且不新增对 `ops.openai` 的依赖。
- `ops.openai` 仅保留 OpenAI 兼容端点控制器与协议 DTO（元信息统一使用 `ops.ai.data.AiMeta`），不再新增
  共享能力；当前 `ops/agent` 与 `ops/openai` 并行运行测试，待 `ops/agent` 稳定后将丢弃 `ops/openai`。
- 前端消息与操作 DTO 使用基座消息语义（`agent.data` 下的 `AiMessageVo`/`AiOperateDto`/`AiToolDefinitionDto` 等），
  `AiOperateDto` 继承 `ops.ai.data.BaseAiOperateDto`（`meta`/`enableFullAccess`/`truthContent` 与 `extractModel()`）。
- 前端 `assets/ops/agent` 与 `assets/ops/open-ai` 独立存储 key 与请求路径，互不影响；`ops.openai` 移除后 open-ai 页面
  一并清理。

---

## 2. 后端接口设计

统一前缀：`@RequestMapping(OpsConsts.SPEL_BASE_URL + "/agent")`（默认 `/ops/agent`）。
控制器条件：`@ConditionalOnExpression("${i2f.springboot.ops.agent.enable:false}")`（独立于 open-ai 开关），
`@ConditionalOnClass(RestTemplate.class)`，实现 `IOpsProvider`。

| 端点                   | 方法   | 说明                                                                              |
|----------------------|------|---------------------------------------------------------------------------------|
| `/`                  | GET  | 转发 `./index.html`                                                               |
| `/models`            | POST | 解密请求后 GET `{baseUrl}/models`，Bearer apiKey，返回 data 列表                           |
| `/tmp-file/upload`   | POST | MultipartFile + OpsSecureDto，摘要校验（字段名 `md5`，算法 SHA-256），`TmpFileTools.saveFile` |
| `/tmp-file/download` | POST | 下载临时文件；`parsedText=true` 时文本解析并在文件名后追加 `.parsed.txt`                            |
| `/tmp-file/inline`   | GET  | inline 预览；Office 格式经 `OfficeFormatUtil.convertOfficeFile` 转换                    |
| `/tool/tags`         | POST | 返回全部工具标签（`TreeSet`）                                                             |
| `/async/task/query`  | POST | 查询 `AsyncTaskDispatcher` 任务状态                                                   |
| `/stream`            | POST | SSE 主入口（5 分钟超时）：每次请求构建本次会话并驱动                                                   |
| `/interject`         | POST | 运行中插话：查活跃运行上下文 → 锁内确认运行态并经 `agent.append` 入待投递队列，登记原 VO 映射后立即返回                 |
| `/cancel`            | POST | 取消当前运行：置中断开关并 interrupt 驱动线程，基座识别为 interrupted                                  |
| `/tts/qwen/generate` | POST | 千问 TTS 生成（复用 ops.ai TTS，`AgentTtsOpsController`）                                |
| `/tts/server/speak`  | POST | 服务端 TTS 播放（复用 ops.ai TTS，`AgentTtsOpsController`）                               |

### 2.1 加密链路

- 请求：`POST` body 为前端加密产出（`OpsSecureDto`），后端 `transfer.recv(reqDto, AgentOperateDto.class)` 解密并反序列化为
  `AgentOperateDto`；`/tmp-file/upload` 在 Multipart 中携带 `OpsSecureDto` 字段。
- 普通响应：`OpsSecureReturn<OpsSecureDto>`（加密 `transfer.success/error` / 明文 `OpsSecureReturn.success/error`）。
- SSE 每条数据事件（`SseSecureWriter`）：
    - 加密输出（`req.encryptOutput=true`）：`transfer.success(text)`（输出前补 `OpsTimeCounter.begin()`），
      `attrs.type = 事件类型`；
    - 明文输出：`OpsSecureReturn.success(text)`，`attrs.type = 事件类型`；
    - 其中 `text` 为事件对象序列化后的 JSON 字符串。
- 错误信封：`sendError` 输出 code=500 的 `OpsSecureReturn`，不附带 `attrs.type`（加密/明文同上，加密前补
  `OpsTimeCounter.begin()`）。
- 流结束：发送 `data === "[DONE]"` 的信封，按 `encryptOutput` 决定加密或明文。
- 写操作在 `sendLock` 内串行化；写失败置 `closed=true` 停止后续写出；`complete()/completeWithError()` 幂等。

---

## 3. 请求驱动模型

### 3.1 核心原则

- **不设服务端长期会话表**：不按 sessionId 持有 `HitlAgent` / `HitlAgentSession`；每次 `/stream` 请求重新构建。
- **无跨请求服务端状态**：历史消息、`sessionRecordsMap`、`recycleMap`、`lruToolNames`、`truthContent`、`memoryBucket`、
  `toolPreCalledResultList`、`toolApprovalList` 等全部由前端随请求携带。
- **运行期上下文分层**：基座 `HitlRuntimeContext` 统一提供
  `model()/toolManager()/ragWorker()/skillsTools()/jsonSerializer()/toolPool()/embeddingCache()/plugins()`（全部无参获取方法；
  `plugins()` 默认 `HitlPluginRegistry.EMPTY`）。
    - Agent 自身上下文：直接复用容器中注册的 `HitlAgent` Bean（`AiAgentAutoConfiguration` 注册，已挂载
      `ContextHitlRuntimeContext` Bean）；Bean 缺失时抛 `IllegalStateException`，提示开启
      `i2f.springboot.ai.agent.hitl.enable=true`，不提供本地兜底实例；`ContextHitlRuntimeContext.plugins()` 收集容器中
      全部 `HitlAgentPlugin` Bean（`context` 为 null 返回空注册表）。
    - 会话级覆盖：创建 Session 后以 `new DelegatingHitlRuntimeContext(agent.getRuntimeContext())` 包装，
      依次 `withToolManager(toolWrapper)`、`withModel(AgentModelFactory.create(req))`、`withRagWorker(ragWorker)`、
      `withSkillsTools(skillsTools)`，并 `session.setRuntimeContext(...)`；不覆盖 `plugins`（继承容器与 Agent 级插件；
      `DelegatingHitlRuntimeContext.withPlugins(...)` 可按需追加请求级插件，Session 级 `session.addPlugin(...)` 亦可，
      均为 transient 随请求丢弃；ops 当前未注册任何插件）。
    - 解析规则：`HitlAgent.resolveRuntime(session)` 为 Session 指定优先，否则 Agent 自身；基座内部推理与工具执行统一通过
      `resolveRuntime(session)` 获取依赖。
    - 插件管线合并：`resolvePipeline(session)` 合并内置插件、旧 API 适配器与各层注册表（优先级低 → 高：内置
      `HitlBuiltinPlugins` → 旧 API 适配器 `HitlLegacyAdapterPlugins` → 容器 `runtime.plugins()` → Agent 级 → Session 级；
      同名按 `name()` 后者覆盖前者并移尾），管线快照按 `session.pluginPipeline` 脏标记双检重建。
- **委托覆盖规则**：`DelegatingHitlRuntimeContext` 不设 override 标志字段，每个无参 getter 均为「本类字段非空用本类的，
  否则委托 parent」；链式 `withXxx` 不支持显式覆盖为 `null`。
- **共享重资源，避免泄漏**：
    - `toolPool`：基座默认指向进程级共享 `HitlAgent.SHARED_TOOL_POOL`（核心 `cpus*2+2`、最大 `cpus*4+2`、队列 512、
      `CallerRunsPolicy`），适配层不显式设置；
    - `embeddingCache`：未显式注入时由默认实现回退 `RagEmbeddingCache.sharedEmbeddingCache()` 进程级共享单例；
  - `DynamicToolLoaderTools` / `RecycleTools`：仅复用 `AiToolsAutoConfiguration` 注册的 Bean（属性
    `i2f.springboot.ai.tools.dynamic-tool-loader.enable`、`i2f.springboot.ai.tools.recycle.enable`），
    `AgentChatService.collectLocalToolBeans()` 收集后传入 `AgentToolManagerWrapper`，不本地创建兜底实例；
      - `driverPool`：由 `AgentChatService` 持有，`HitlAgent.createPool(cpus*2+2, cpus*4+2, 16)`，`destroy()` 时关闭；
        不关闭 `SHARED_TOOL_POOL`。
- **模型按请求构建、会话级隔离**：`AgentModelFactory.create(req)` 基于 `meta.baseUrl/apiKey`（`ops.ai.data.AiMeta`，由
  `ops.ai.data.BaseAiOperateDto` 提供）与 `completion.model` 构建基座 `HttpOpenAiStreamAiModel`（独立
  `HttpOpenAiModelStreamApi`）；基座 `HitlModelInvoker` 每轮推理通过 `agent.resolveRuntime(session).model()` 获取，
  请求结束随 Session 丢弃。
- **上下文按请求创建**：`AgentContextMapper.map(req, fixedToolCount)` 构建新的 `HitlAgentContext`（不含模型配置）。
- **会话扩展按请求写入**：创建 Session 后写入 `session.extensions` 请求级扩展键（`agent.sessionId`、`agent.action`、
  `agent.model`、`agent.sessionRecordsMap`，以及提示词注入时写入的 `agent.promptMessages` 载体队列），不写入 apiKey 等敏感信息。
- 请求处理完成（含异常）即丢弃临时 Session 与运行期上下文，可被 GC 回收。

### 3.2 运行期临时 ActiveRun 注册表

> 仅用于在单次 `/stream` 请求的流式驱动期间支持 `/interject` 与 `/cancel`；请求结束（finally）立即注销。

- `AgentActiveRunRegistry`：`ConcurrentHashMap<String, AgentActiveRun>`，提供
  `register/unregister/get/cancel/size/isValidSessionId/requireValidSessionId`；
  `SESSION_ID_PATTERN = "^[A-Za-z0-9_-]{1,128}$"`。
- `register` 使用 `putIfAbsent`：同一 `sessionId` 已有活跃运行时抛出
  `IllegalStateException("session is already running: ...")`，
  注册成功后标记 running；`unregister(sessionId, run)` 仅当仍是同一实例时移除；`cancel(sessionId)` 对运行中实例
  置位中断开关并中断驱动线程，返回是否成功取消。
- `AgentActiveRun` 字段：
    - `sessionId`、`AgentOperateDto req`、`HitlAgent agent`、`HitlAgentSession session`、`SseSecureWriter writer`、
      `HttpServletRequest httpRequest`；
    - `AtomicBoolean hasAttachFiles`、`CopyOnWriteArrayList<FileAttachMessage> toolFileMessages`、
      `CopyOnWriteArrayList<AsyncTaskMessage> asyncTaskMessages`；
  - `Map<String, String> sessionRecordsMap`、
    `Map<HitlMessage, AiMessageVo> interjectMessageMap`（`IdentityHashMap` 包装，按对象身份找回插话原 VO）；
  - `volatile Thread driverThread`（`bindDriverThread/unbindDriverThread` 同步维护）、`startTime`；
      - 提供 `collectSendToLlmAttachFiles/collectSendToUserAttachFiles/collectAsyncTasks/clearCollectedToolMessages`
        等采集方法。

### 3.3 每轮 `/stream` 处理流程（统一重建）

`AgentChatService.stream(reqDto, httpRequest, emitter)`：

1. **解密与解析**：`transfer.recv(reqDto, AgentOperateDto.class)` 解密并反序列化为 `AgentOperateDto`；
   解密/解析失败直接发送解码错误信封（`sendError` → `sendDone` → `complete`）。
2. **校验**：`meta` 非空；`meta.baseUrl` 非空且以 `http(s)` 开头；`completion` 非空；`completion.model` 非空；
   `completion.messages` 非空且数量 ≤ 2000；每条 user/system/tool/assistant 文本（`getText()`）长度 ≤ 2MB。校验失败发送错误信封并结束。
3. **异步驱动**：`CompletableFuture.runAsync(() -> executeStream(...), driverPool)`。
4. **准备会话与请求级上下文**（`buildRun`）：
    - `resolveSessionId(req)`：合法则使用原值，否则 `HitlAgentSession.newSessionId()`；
    - 清理线程上下文（`AgentToolContextAdapter.clear()`）；
    - 规范化 `recycleMap`（`ConcurrentHashMap`，过滤 null key/value 并写回 req）；
      `SessionRecordTools.replaceAllInContextHolder(req.getSessionRecordsMap())` 并将结果写回 req；
      `MemoryTools.setMemoryBucket(req.getMemoryBucket())`；
   - `AgentMessageConverter.toHitlMessage` 将 `AiMessageVo` 列表转换为种子 `HitlMessage`（`thinking` 直接由
     `AiMessageVo.assistant.thinking` 携带）；
    - `new AgentToolManagerWrapper(toolManager, req, collectLocalToolBeans())`，并
      `collectFixedToolNames(req, hasAttachFiles, wrapper.listTools())`；
   - `AgentContextMapper.map(req, fixedToolNames.size())` 与 `createAgent()`（直接使用基座 `AiAgentAutoConfiguration`
     注入的 `hitlAgent` Bean，缺失时抛异常提示开启 `i2f.springboot.ai.agent.hitl.enable`）；
    - `agent.createSession(seedReq, ctx)`，设置 `session.setSessionId(sessionId)`、写入扩展键
      `agent.sessionId/agent.action/agent.model/agent.sessionRecordsMap`，并
      `session.setRuntimeContext(buildSessionRuntime(agent, toolWrapper, req))`；
   - 创建 `AgentActiveRun`，记录 `hasAttachFiles`，并
     `ctx.setToolCallInterceptor(new AgentToolResultInterceptor(run))`（基座 `HitlToolCallInterceptor` 拦截附件/异步任务返回值）；
   - 系统提示词注入：`promptInjector.needInjectSystemPrompt(seedMessages)` 计算一次后
     `session.promptInjector(promptInjector.forRequest(req, needInjectSystemPrompt))`，由基座每轮推理前回调，不写入
     Session 历史；
    - `session.setRecycleMap(recycleMap)`；
      `session.setLruToolNames(buildLruToolNames(req.getLruToolNames(), fixedToolNames))`
      （固定工具前置并去重）；`session.setToolPreCalledResultList(req.getToolPreCalledResultList())`；
    - `new AgentEventBridge(run, converter, modelName)` 订阅 `session.onEvent(bridge::handle)`。
5. **注册与驱动**（`executeStream`）：
    - `run.bindDriverThread(Thread.currentThread())`（先绑定驱动线程，保证 `/cancel` 及时中断且不被基座启动时的中断开关复位吞掉）→
      `AgentActiveRunRegistry.register(run)`（同 sessionId 运行中抛异常）→
      `AgentToolContextAdapter.begin(run)` → 发送 progress 事件 `"请求处理中..."`；
    - `drive(run)` 分支：
        - `req.toolApprovalList` 非空：直接 `agent.resolveApproval(session, approvals)`；
        - 否则若 `req.interject` 非空且 `!run.isSummaryHistoryAction()`：转换插话并
          `run.registerInterjectMessage(msg, interject)` 后 `agent.append(session, append)`；
        - 否则 `agent.resume(session)`。
    - 基座 `runGenerateLoop` 自动完成多轮「推理 → 审批 → 工具执行 → 再推理」，直到
      `finish / approval / limited / interrupted / error`。
6. **收尾与清理**：
    - 正常结束：`AgentToolContextAdapter.finishEcho(run)` → `writer.sendDone()` → `writer.complete()`；
    - 异常：发送错误信封 → `sendDone` → `complete`；
   - finally：`AgentActiveRunRegistry.unregister(sessionId, run)` → `run.unbindDriverThread(Thread.currentThread())` →
     `AgentToolContextAdapter.clear()`（内含 `ToolCallContextHolder.clear()` 与 `Thread.interrupted()`）。

### 3.4 审批流程（跨请求重建）

1. 请求 1：模型返回 `assistant(toolCallRequestList)`，基座判定需审批 → 暂停 `approval`，发 `ACTION_APPROVAL_REQUIRED`
   （data 含 `toolCalls`/`approvals`）→ 桥接层转发 `action_approval_required` 后结束流。
2. 前端弹窗确认/拒绝 → 请求 2：全量 `completion.messages`
   （末尾仍是 `assistant(toolCallRequestList)`）+ `req.toolApprovalList`。
3. 后端重建 Session 后 `agent.resolveApproval(session, approvals)`；基座执行工具（拒绝项工具结果文案为
   `call tool error! class java.lang.IllegalStateException: user reject tool execute` + 拒绝原因）→ 自动继续推理。

审批策略：

1. `enableFullAccess=true`：使用基座 `FullAccessHitlToolCallApprovalStrategy`，全部免审批；
2. 否则 `enableFullAccess=false`：使用 `AgentApprovalStrategy`：
    - 工具定义 tags 包含 `auto` 且自动审批标签集合包含 `auto`：免审批；
    - 工具定义 tags 非空且全部包含于自动审批标签集合：免审批；
    - 其余（含工具定义不存在、tags 为空）：需要审批。

> 基座单轮 `inferRound` 末尾清空 `toolCallApprovalList` / `toolPreCalledResultList` 容器内容（保留容器实例），因此
> 创建 Session 后、`resume` 前预置的审批/预执行数据在 `executeCall` 时始终有效；审批门前触发 `TOOL_REQUESTS_PARSED`
> 钩子并重读 `tool_calls`，随后 `HitlPluginInvoker.onToolCallsApproval` 先以新列表重置审批表，按
> `toolManager.listTools()` 建立工具定义映射后为本轮每个 toolCall 预置 `reject=needApproval`
> （默认需审批）。审批判定优先走 `ApprovalPolicy` 插件链
> （任意策略 `needApproval(...)` 为 true 即需审批，只能收紧；异常按 `failOpen` 处理），无启用策略时回退
> `ctx.toolCallApprovalStrategy` 再回退默认策略；ops
> 的 `AgentApprovalStrategy` / `FullAccessHitlToolCallApprovalStrategy`
> 由 `ApprovalStrategyPluginAdapter`（order 0）适配入链。

### 3.5 总结轮（summary-history）

- 与普通对话**完全一致**：前端全量消息末尾附带总结提示 user 消息，后端按普通 `UserMessage` 输入驱动推理；
- 不启用基座 `HitlMessage.fromSummary` / `HitlRequest.Action.summary` / `ACTION_SUMMARY_DONE`；
  因此 `summary_done` 暂停态与 `action_summary_done` 事件均不产生（桥接层包含该事件的转发分支）；
- `action == "summary-history"` 时忽略 `interject`（`/interject` 也拒绝总结轮）；
- 前端使用 `options.action == 'summary-history'` 执行本地归档，`summaryNeedContinue` 仅前端用于后续追加 `continue`
  消息发起下一轮 `/stream`，后端不依赖该字段。

### 3.6 插话与取消

- `/interject`（POST 加密信封，携带 `sessionId` + 插话消息）：
    1. 校验 `sessionId` 符合白名单格式、`interject` 非空；
  2. 查 `AgentActiveRunRegistry` 得到活跃 `AgentActiveRun`，不存在或 `isSessionRunning(session)`（通过
     `session.computeResult(s -> s.isRunning())` 在会话互斥锁内读取运行态）为 false 返回
       `{accepted:false, message:"session is not running!"}`；总结轮返回
       `{accepted:false, message:"summary history round does not accept interject!"}`；
    3. 转换插话消息为 `HitlMessage`（不支持的消息类型抛
       `IllegalArgumentException("unsupported interject message type: ...")`）；
  4. `run.registerInterjectMessage(msg, interject)` 先登记原始 `AiMessageVo` 映射，避免入队后被驱动线程立即投递回显时匹配不到；
  5. `enqueueInterject(run, msg)`：通过 `session.computeResult(...)` 在会话互斥锁内确认 `session.isRunning()` 后仅经
     `agent.append` 入待投递队列（运行态下只入队不驱动），失败返回 `{accepted:false, message:"session is not running!"}`；
  6. 返回 `{accepted:true, message:"interject accepted!"}`；
  7. 基座在安全边界消费队列时发 `ECHO_INTERJECT`，桥接层通过身份映射找回原 `AiMessageVo` 转发 `echo_interject`。
- `/stream` 请求中若携带 `interject` 字段：在驱动前转换并注册后通过 `agent.append(session, append)` 入队，由基座在安全边界投递并回显。
- `/cancel`（POST 加密信封，携带 `sessionId`）：校验后 `AgentActiveRunRegistry.cancel(sessionId)` →
  `AgentActiveRun.cancel()` 先 `ctx.setInterrupt(true)`，再在同步块内对 `driverThread` 执行 `interrupt()`；
  基座 `runGenerateLoop` 在检查点识别中断，驱动异常路径中 `HitlAgent.drive` 的 catch 会先判断 `isInterrupted(session)`
  并统一映射为 `interrupted` 状态（不会标成 error）；驱动线程 finally 经 `AgentToolContextAdapter.clear()` 复位中断状态。

### 3.7 驱动线程

- `/stream` 返回 `SseEmitter`（5 分钟超时），驱动逻辑通过 `CompletableFuture.runAsync` 提交到 `driverPool`。
- 驱动线程同步执行 `agent.resume/resolveApproval/append`，事件同步回调 `AgentEventBridge` → `SseSecureWriter` 串行写 SSE。
- 客户端断开导致 SSE 写失败：`SseSecureWriter` 标记失效并停止继续写，不强杀驱动；日志只记录类型/阶段，不记录密钥。
- 工具并发执行使用 `agent.resolveRuntime(session).toolPool()`（默认 `HitlAgent.SHARED_TOOL_POOL`），
  工具线程上下文由基座 `ToolCallContextHolder.copyOf()` 传播。

---

## 4. 事件映射表（基座 → 前端协议）

| HitlAgentEventType         | 前端 attrs.type                 | 前端 data 结构                                                                     | 说明                                                                                           |
|----------------------------|-------------------------------|--------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------|
| `ECHO_PROGRESS`            | `echo_progress`               | `String`                                                                       | 驱动阶段进度                                                                                       |
| `ECHO_SYSTEM_INJECT`       | `echo_system_inject`（或载体细分事件） | `AiMessageVo{echo_system_inject: SystemMessage}`                               | 系统注入；若命中 `AgentPromptInjector` 预构建载体队列（文本一致），直接发送队首 `AiMessageVo` 并以其 `type` 作为事件类型          |
| `ECHO_SKILL`               | `echo_skill`                  | `AiMessageVo{echo_skill: SystemMessage}`                                       | 技能清单                                                                                         |
| `ECHO_DYNAMIC_TOOL`        | `echo_dynamic_tool`           | `AiMessageVo{echo_dynamic_tool: SystemMessage}`                                | 动态工具提示                                                                                       |
| `ECHO_LRU_TOOLS`           | `echo_lru_tools`              | `List<String>`（data 透传）                                                        | 模型调用前一步回显的 LRU 工具名列表（`session.lruToolNames` 拷贝；前端据此同步下一轮的 `lruToolNames`）                    |
| `DEFINITION_TOOL`          | `definition_tool`             | `AiToolDefinitionDto`                                                          | 工具定义（name/description/parameterNames/tags/bindClass/bindMethod）                              |
| `REQUEST_TOOL`             | `request_tool`                | `AiMessageVo{request_tool: AiRequestToolMessage}`                              | 工具调用请求（对 `ToolCallRequest` 做 copy，并按 id 记录映射）                                                |
| `ECHO_TOOL`                | `echo_tool`                   | `AiMessageVo{echo_tool: AiEchoToolMessage}`                                    | 工具结果回显                                                                                       |
| `TOOL`                     | `tool`                        | `AiMessageVo{tool: ToolMessage}`                                               | 工具结果消息入历史                                                                                    |
| `ECHO_ASSISTANT_DELTA`     | `assistant`                   | `AssistantMessageChunk`（data 透传）                                               | text / thinking / toolCallRequestList / finishReason / usage 增量；chunk 携带有效 usage 时标记本轮已发     |
| `ASSISTANT`                | `assistant_done`              | `{type:"assistant_done", assistant, usage}`                                    | 每轮完整助手消息（`assistant.copy()` 脱敏 transient rawMessage）；若本轮尚未发 usage 且有效，先补发 `echo_usage` 再发本事件 |
| `ECHO_INTERJECT`           | `echo_interject`              | `AiMessageVo`                                                                  | 插话回显（身份映射找回原消息，否则由 `HitlMessage` 反向构建）                                                       |
| `ECHO_RECYCLE_MAP`         | `echo_recycle_map`            | `Map<String,String>`（data 透传）                                                  | 回收引用映射                                                                                       |
| `ECHO_REQUEST_PAYLOAD`     | `echo_request_payload`        | 基座消息语义请求载荷 Map（`{model, stream:true, messages, tools}`）                        | 请求载荷调试回显（messages 为 type/text/thinking/finishReason/toolCallRequestList 等结构）                 |
| `ECHO_ERROR`               | （错误信封，无 type）                 | `OpsSecureReturn.error(msg)`                                                   | 异常输出                                                                                         |
| `ACTION_APPROVAL_REQUIRED` | `action_approval_required`    | `{type, toolCalls, approvals}`（`HitlToolCallApproval{id,reject,rejectReason}`） | 审批暂停；前端弹窗/审批列表                                                                               |
| `ACTION_SUMMARY_DONE`      | `action_summary_done`         | `AssistantMessage`（copy()）                                                     | 当前流程不触发，桥接层保留转发                                                                              |
| `ACTION_RUN_STATUS`        | `action_run_status`           | `String`（data 透传）                                                              | 运行状态变化                                                                                       |
| （结束）                       | 无（普通信封）                       | `"[DONE]"`                                                                     | 流结束标记（按加密开关输出）                                                                               |

补充说明：

- 桥接层仅转换上述基座事件；`ECHO_USAGE` 由桥接层在 `ASSISTANT` 时按需补发（data 为基座 `AiUsage`：
  `{inputTokens, outputTokens, totalTokens}`），
  避免与 chunk 中的 usage 重复累加。
- 适配层在驱动线程内直接通过 `SseSecureWriter` 发送的事件（不经过 `session.fireEvent`）：
  `echo_truth_content`、`echo_truth_prompt`、`echo_loop_engineering`、`echo_session_records_map`、`echo_truth_sync`、
  `echo_attach_files`、`echo_async_tasks`，以及 `echo_usage`（由桥接层按需发送）。
- 提示词事件按槽位正序发射（`ECHO_DYNAMIC_TOOL` → `ECHO_SKILL` → `ECHO_SYSTEM_INJECT`），且提示词阶段
  `applyPromptContributors` 先于工具阶段 `applyToolStage`（`DEFINITION_TOOL`）；`ECHO_LRU_TOOLS` 在工具调用完成、
  模型调用前一步发射（`enableTools && enableLruTools`，此时 LRU 名称列表最终确定）；`AgentPromptInjector`
  经 `PromptInjectorPluginAdapter` 位于 `DYNAMIC_TURN` 槽位（最后装配、最靠近对话消息），`ECHO_SYSTEM_INJECT` 正序到达，
  桥接层按预构建队列顺序消费。
- 插件异常（`ECHO_ERROR` data）可能为 `plugin [<name>] error on action: 异常类全名: 消息`，桥接层统一转为错误信封；
  变换/决策类插件异常默认 fail-fast（`plugin [<name>] failed on <action>: ...`，`failOpen()=true` 时忽略）。

---

## 5. 消息与数据转换设计

### 5.1 前端消息 → HitlMessage（入参，全量种子）

输入类型：`List<AiMessageVo>`（`completion.messages`）。`AiMessageVo` 直接承载基座消息子类，每项形如
`{ type, user?: UserMessage{text,files}, assistant?: AssistantMessage{text,thinking,finishReason,toolCallRequestList,usage}, system?: SystemMessage{text}, tool?: ToolMessage{id,text,request}, attachFiles?, echo_*? }`。

- `user`：
    - `UserMessage.text` 为文本（`AiMessage` 语义，字段名为 `text`）；
    - 存在 `attachFiles` 时：`enableVisionImage=true` 时遍历附件生成 `filesList`（`metadata.toMap()`），图片后缀
      （`.png/.jpg/.jpeg/.webp/.bmp`）经 `ImageCompressor.compressImage(file, "compress.jpg",
      vision.imageMaxSizeKb, vision.imageMaxDimension)` 压缩（输出文件已存在则复用，quality<0 用原图）后转为 base64
      data-url 并写入 `UserMessage.files`（`AiFile`），同时在对应 `filesList` 项写入 `imageIndex`；用户文本追加
      `\n\n<upload_files>\n{prettyJson(filesList)}\n</upload_files>`；存在附件时置 `hasAttachFiles=true`；
- `assistant`：直接读取 `AssistantMessage` 的 `text` / `thinking` / `toolCallRequestList`
  （`thinking` 字段直接携带，无需从原始 JSON 提取）；规范化时 `toolCallRequestList` 非空则 `finishReason=TOOL_CALL`，
  否则 `finishReason=STOP`，且不复制 transient `rawMessage`；
- `tool`：`ToolMessage(id, text)`，`request`（`ToolCallRequest`）存在时 `copy()`；
- `system`：`SystemMessage(text)`；
- 其余非标准类型（`echo_*`、`request_tool` 等展示项）返回 null 并被忽略。

### 5.2 Hitl 事件 → 前端协议（出参）

- `ECHO_ASSISTANT_DELTA` → `assistant`：直接透传基座 `AssistantMessageChunk`（字段 `text` / `thinking` /
  `finishReason` / `toolCallRequestList` / `usage`）；空分片由基座过滤，chunk 携带有效 usage 时标记本轮已发。
- `ASSISTANT` → `assistant_done`：`{type:"assistant_done", assistant: AssistantMessage(copy), usage: AiUsage}`；
  若本轮尚未在分片中发送 usage 且 usage 有效，先发 `echo_usage`（`AiUsage`：`inputTokens/outputTokens/totalTokens`）。
- `REQUEST_TOOL` → `AiRequestToolMessage{call: ToolCallRequest(copy), text:"call_id=...\nfunction_name=...\narguments=..."}`。
- `ECHO_TOOL` → `AiEchoToolMessage{message: ToolMessage, call: ToolCallRequest, text:"call_id=...\nfunction_name=...\ncall_result=..."}`；
  `TOOL` → `AiMessageVo{type:"tool", tool: ToolMessage}`。
- `DEFINITION_TOOL` → `AiToolDefinitionDto`（name/description/parameterNames/tags/bindClass 简单类名/bindMethod 方法名）。
- `ECHO_REQUEST_PAYLOAD` → `{model, stream:true, messages, tools}` 的基座消息语义 Map（messages 的每一项包含
  `type` 及对应 `text` / `thinking` / `finishReason` / `toolCallRequestList` / `files` / `request` 等）。
- `ECHO_INTERJECT` → 桥接层用 `IdentityHashMap<HitlMessage, AiMessageVo>` 找回原消息转发；找不到时由
  `HitlMessage` 反向构建（assistant/tool 使用 `copy()`）。

### 5.3 工具上下文适配

`ops.ai` 公共工具（`ops.ai.tools` 的 `SessionRecordTools`、`LoopEngineeringTools`、`TruthStoreTools`、`WebjsTools`、
`TmpFileTools` 等，`i2f.springboot.ai.rags` 的 `MemoryTools`，以及基座 `RecycleTools`）依赖 `ToolCallContextHolder` 中的约定键和
`HttpServletToolContextUtil`（`ops.ai.util`）。`AgentToolContextAdapter.begin(run)` 在驱动线程内、调用
`agent.resume/append/resolveApproval` 之前注入：

- `HttpServletToolContextUtil.fillToolContext(httpRequest)`；
- `ToolCallContextHolder.put("req", run.getReq())`；
- `ToolCallContextHolder.put(SessionRecordTools.TOOL_CONTEXT_KEY, run.getSessionRecordsMap())`；
- `RecycleTools.setRecycleMap(session.getRecycleMap())`（与 `session.recycleMap` 同一实例）；
- `MemoryTools.setMemoryBucket(req.getMemoryBucket())`。

驱动结束收尾（`finishEcho(run)`，按序发送）：

1. `echo_truth_sync`：`enableTruth=true` 时，发送最新 `req.truthContent`（`SystemMessage` 放入 `echo_truth_sync`
   字段，载体 `AiMessageVo`）；
2. `echo_attach_files`：
   -
   面向用户：`AiMessageVo{type:"echo_attach_files", echo_attach_files: SystemMessage("tool response files"), attachFiles}`；
    - 面向模型：`AiMessageVo{type:"user", user: UserMessage("here is tool returns files"), attachFiles}`（`sendToLlm` 附件）；
3. `echo_async_tasks`：
   `AiMessageVo{type:"echo_async_tasks", echo_async_tasks: SystemMessage("tool response async tasks"), asyncTasks}`；
4. `echo_session_records_map`：`sessionRecordsMap` 非 null 时发送；
5. `echo_recycle_map`：由基座 `HitlHistoryCompactor.recycleToolMessage` 发射 `ECHO_RECYCLE_MAP`，经桥接层转发（收尾阶段不重复补发）。

清理（`clear()`）：`ToolCallContextHolder.clear()` 并复位线程中断状态 `Thread.interrupted()`。

### 5.4 工具过滤与固定工具

`AgentToolManagerWrapper implements ToolManager`（作为会话运行期上下文的 `toolManager()`，其 `listTools()` 是基座
`applyToolStage` 的工具来源）：

- `listTools()`：合并本地工具与委托 `ToolManager` 工具（本地优先，委托工具 `putIfAbsent`），并按 `bindClass` 过滤：
    - `MemoryTools`：`enableMemories`；
    - `TruthStoreTools`：`enableTruth`；
    - `SkillsTools`：`enableSkills`；
    - `RagTools`：`enableRags`；
    - `DynamicToolLoaderTools`：`enableLruTools`；
    - `RecycleTools`：`enableRecycleToolMessage || enableRecycleToolArgument`；
- 本地工具：仅复用基座 `AiToolsAutoConfiguration` 注入的 `DynamicToolLoaderTools`/`RecycleTools`
  Bean（`collectLocalToolBeans()`），
  不本地创建兜底实例；
- `callTool()`：本地工具走 `ToolRawHelper.invokeTool`，其余委托原始 `ToolManager`；
- 特殊返回值拦截：由基座 `HitlToolCallInterceptor`（`AgentToolResultInterceptor`）拦截
  `TmpFileTools.FileAttachMessage` / `AsyncTaskMessage`，采集到 `AgentActiveRun` 并返回其 `getContent()` 文本；
- 固定工具集合（不被 LRU 裁剪）：按 `name.contains(checkName)` 匹配以下分组：
    - 无条件：`DynamicToolLoaderTools`、`SessionRecordTools`；
    - `hasAttachFiles` 时：`TmpFileTools`；
    - `enableTruth` 时：`TruthStoreTools`；
    - `enableMemories` 时：`MemoryTools`；
    - 回收开关开启时：`RecycleTools`；
    - `enableLoopEngineering` 时：`LoopEngineeringTools`。
- 固定工具绕过方式：固定工具名前置写入 `session.lruToolNames`（去重），并把 `ctx.maxLruToolsCount` 设为
  `前端 lruToolMaxSize（默认 20）+ 固定工具数`；其中 `SessionRecordTools`/`TmpFileTools`/`TruthStoreTools`/
  `MemoryTools`/`LoopEngineeringTools` 不在基座 `isFixedTool` 内置四类中，必须依赖前置 `lruToolNames` 与名额补偿避免被裁剪；
  前置写入同时保证这些固定工具名出现在 `echo_lru_tools` 回显的 payload 中（基座 payload 为 `session.lruToolNames` 拷贝）。

基座插件工具阶段（`HitlPluginCoordinator.applyToolStage`，`ctx.enableTools=true` 时执行）：

1. 收集来源：`runtime.toolManager().listTools()`（即 `AgentToolManagerWrapper` 已过滤列表）+ 全部 `ToolContributor` 贡献
   的工具；
2. 计算保护名单：`HitlContextInjector.isFixedTool` 命中的基座四类工具 + 各 `ToolFilter.protectedToolNames`；
3. 按注册顺序归约 `ToolFilter` 链：内置 `LruToolFilter`（`builtin:tool:lru-filter`，order 1000）保留
   `max(3, maxLruToolsCount*0.25)` 个头部 LRU 名 → 追加 embedding 推荐工具（`enableLruToolRecommend`）→ 追加其余
   `lruToolNames` → 截断至 `maxLruToolsCount` → 遍历来源追加 `isFixedTool` 命中工具 → 回写 `session.lruToolNames`；
4. 恢复被 filter 裁掉的保护名单工具并追加至尾部；
5. 逐个工具发射 `DEFINITION_TOOL` 并写入 `modelReq.toolList`；`ECHO_LRU_TOOLS` 不在此阶段发射，而是在 `inferRound`
   工具调用完成之后、模型调用前一步发射 `session.lruToolNames` 的拷贝（`enableTools && enableLruTools` 时）。

> 说明：`AgentChatService.buildLruToolNames` 前置固定工具并去重，不截断容量、不过滤源中不存在的名称；超容量或本轮刚提升/
> 刚动态加载的工具名，由下一轮基座 `LruToolFilter` 按 `maxLruToolsCount` 裁剪收敛。

---

## 6. 配置映射（AgentOperateDto / AiOperateDto → HitlAgentContext）

| 前端字段                                                                                                                                                              | HitlAgentContext 映射                                                                                  | 说明                        |
|-------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------|---------------------------|
| `enableTools`                                                                                                                                                     | `enableTools`                                                                                        | 工具总开关；并行执行与结果顺序对齐固定为 true |
| `enableSkills`                                                                                                                                                    | `enableSkills`；`enableSkillRecommend` = `enableToolRecommendByIntentRecognize`；推荐个数 5                | 技能开关                      |
| `enableRags`                                                                                                                                                      | `enableRags`；`enablePositiveRag=false`                                                               | RAG 开关                    |
| `enableLruTools`                                                                                                                                                  | `enableLruTools`                                                                                     | LRU 开关                    |
| `lruToolMaxSize`                                                                                                                                                  | `maxLruToolsCount` = `lruToolMaxSize`（默认 20）+ 固定工具数                                                  | 固定工具名额补偿                  |
| `enableToolRecommendByIntentRecognize`                                                                                                                            | `enableLruToolRecommend`（基座 embedding 语义推荐）                                                          | 工具推荐开关                    |
| `enableEchoRequestPayload`                                                                                                                                        | `enableEchoRequestPayload`                                                                           | 请求载荷回显                    |
| `enableMergedSystemMsg`                                                                                                                                           | `enableMergeTopSystemMessage`                                                                        | 合并置顶 system               |
| `enableRecycleToolMessage` + `recycleToolMessageLastKeepCount/MinLength`                                                                                          | `enableRecycleToolMessage`；保留条数/最小长度（非正数回退 10/512）                                                   | 回收工具结果                    |
| `enableRecycleToolArgument` + `recycleToolArgumentLastKeepCount/MinLength`                                                                                        | `enableRecycleToolArgument`；保留条数/最小长度（非正数回退 10/512）                                                  | 回收工具参数                    |
| `enableFullAccess`                                                                                                                                                | 基座 `FullAccessHitlToolCallApprovalStrategy`（全部免审批）                                                   | 全量放行                      |
| `autoApprovalToolTags`                                                                                                                                            | `AgentApprovalStrategy`（自动审批标签集）                                                                     | 前端自动审批标签                  |
| `action`                                                                                                                                                          | `action == "summary-history"` 仅控制忽略插话与拒绝 `/interject`                                                | 不映射基座 summary action      |
| `completion.model` / `meta.baseUrl` / `meta.apiKey`                                                                                                               | 会话级 `DelegatingHitlRuntimeContext.withModel(AgentModelFactory.create(req))`                          | 每请求构建模型、会话级隔离             |
| `toolPreCalledResultList`                                                                                                                                         | `session.toolPreCalledResultList`（`HitlToolPreCalledResult{id, content}`，基座类型直接透传）                   | 预执行结果                     |
| `recycleMap`                                                                                                                                                      | `session.recycleMap`                                                                                 | 回收映射同步                    |
| `lruToolNames`                                                                                                                                                    | `session.lruToolNames`（固定工具名前置并去重）                                                                   | 同步暴露工具                    |
| `toolApprovalList`                                                                                                                                                | `agent.resolveApproval(session, approvals)`（`HitlToolCallApproval{id,reject,rejectReason}`，基座类型直接透传） | 审批回填                      |
| `sessionRecordsMap` / `memoryBucket` / `truthContent` / `enableTruth` / `enableMemories` / `enableLoopEngineering` / `enableAgentsMarkdown` / `enableVisionImage` | 请求级扩展状态 + 提示注入 + 工具上下文                                                                               | 见第 5 节与 feature.md 第二节    |

> 说明：`meta`、`enableFullAccess`、`truthContent` 来自 `ops.ai.data.BaseAiOperateDto`，由 `AiOperateDto` 与
> `OpenAiOperateDto` 共享。

ops 差异覆盖：`maxHistoryCount=50`、`enableSummaryHistory=false`、`enableKeepHistoryList=false`（每请求临时会话无需归档丢弃
消息，关闭 `historyList` 归档以节省内存）；其余配置使用基座 `HitlAgentContext` 默认值
（`enableParallelToolCalls=true`、`enableAlignToolCallResultOrder=true`、`enablePositiveRag=false`、`enableTruncateHistory=true`、
`enableStructureResult=false`、`maxInferCount=300`、`maxToolCallCount=300`、推荐个数 5 等）；模型、工具包装器、RAG、技能通过会话运行期上下文注入。

旧扩展点与插件管线：控制面 `toolCallApprovalStrategy`、`toolCallInterceptor` 与会话级 `promptInjector` 均由
`HitlLegacyAdapterPlugins` 的适配器接入插件管线（`ApprovalStrategyPluginAdapter` order 0、
`ToolCallInterceptorPluginAdapter` 与 `PromptInjectorPluginAdapter` order `Integer.MAX_VALUE`）；ops 不注册自定义插件。
注意：容器中若存在 `HitlAgentPlugin` Bean，会被 `ContextHitlRuntimeContext.plugins()` 自动收集并对所有 ops 请求生效；
请求级插件应使用 Session 级 `session.addPlugin(...)` 或会话级 `withPlugins(...)`。

---

## 7. 前端改造清单（assets/ops/agent）

前端为单页应用（`index.html` 内联脚本与样式，另外提供 `index.css`、`role-config.json`），离线依赖引用 `../lib/**`。

1. **存储 key**：使用独立 key `ops:agent-chat:data`，与 open-ai 页面互不影响。
2. **相对路径**：接口路径统一为 `../agent/...`（`tmp-file/inline`、`stream`、`interject`、`cancel` 等）。
3. **请求扩展字段**：
    - `req.sessionId`：每会话固定 id，用于 `/interject` 与 `/cancel` 定位运行中的 ActiveRun（无服务端会话状态）；
    - `req.autoApprovalToolTags`：后端审批策略；
    - `summary-history` 时 `req.summaryNeedContinue = !!options.needContinue`（前端后续追加 `continue` 消息使用，后端不依赖）；
    - 每次 `/stream` 携带全量 `completion.messages`。
4. **流式事件处理**：
    - `assistant` delta 累积 + `assistant_done` 定稿当前轮助手消息（写入 `toolCallRequestList`、usage），随后创建新的助手占位；
    - `request_tool`：插入工具调用请求展示（按 id 去重）；
    - `action_approval_required`：根据 `approvals` 构建 `form.toolApprovalList` 并弹审批弹窗；
    - `action_run_status`：可选状态更新；
    - `[DONE]`：仅收尾，不自动续跑（后端在同一请求内完成多轮工具循环，仅审批暂停会结束流）。
    - 审批确认后以请求携带 `toolApprovalList` 与全量消息（末尾 `assistant(toolCallRequestList)`）发起新的 `/stream`。
5. **运行中插话**：运行中分支 `POST ./interject`（加密信封，携带 `sessionId` 与插话消息）；收到 `echo_interject` 后清理
   待回显项；后端返回非运行态时回退为普通发送队列；请求中的 `interject` 字段仍受支持。
6. **webjs 表单工具**：请求前拦截最后一条 assistant 的 webjs 工具调用 → 弹表单 → 写入 `toolPreCalledResultList`
   （基座 `HitlToolPreCalledResult{id, content}`）再发请求。
7. **总结**：`summarySessionHistory` / `requestAutoSummary` / `continueAfterSummaryHistory` 保持可用；
   `action === 'summary-history'` 时归档已有消息并保留摘要，`needContinue` 时追加 `continue` 用户消息发起下一轮。
8. **TTS / 工具标签 / 模型列表 / 上传下载 / 异步任务**：路径均为 `./...`，由 `AgentOpsController` 与
   `AgentTtsOpsController` 提供。

---

## 8. 测试与验收计划

- 编译：`mvn -o -q -pl i2f-springboot/i2f-springboot-ops-starter -am compile -DskipTests`（JDK8）。
- 核心逻辑单元测试：
    - 消息双向转换（user/assistant/tool/system/附件/图片压缩，`AiMessageVo` ↔ `HitlMessage`）；
    - `AssistantMessageChunk` 透传与 `assistant_done` 定稿（text/thinking/toolCallRequestList/usage）；
  - 工具定义 → `AiToolDefinitionDto`；审批项直接使用基座 `HitlToolCallApproval`；
      - 事件映射表覆盖（每个事件类型，含提示词载体队列消费与槽位正序事件顺序）；
      - sessionId 校验、审批策略（含经 `ApprovalStrategyPluginAdapter` 的插件管线判定）、ActiveRun 注册/注销/重复注册拒绝/取消；
      - 旧 API 适配回归（`HitlPromptInjector` / `toolCallInterceptor` / `toolCallApprovalStrategy` 经基座适配器行为一致）。
- 人工/集成验收项（见 `todo.md` 验收清单）：加密开关、模型列表、工具标签、临时文件上传/下载/预览、普通对话流式、
  工具调用自动执行/审批暂停/拒绝回传、多轮工具循环展示顺序、LRU/回收映射/载荷回显、插话、总结、异步任务、webjs 表单、
  TTS、取消/断连后状态、多会话并发隔离。

---

## 9. 风险与注意事项

- **运行期上下文隔离**：共享 `HitlAgent` Bean 或默认 `HitlRuntimeContext` Bean 为单例，请求级依赖只能通过 Session 级
  `DelegatingHitlRuntimeContext` 覆盖，不得写入共享 Bean；`DelegatingHitlRuntimeContext` 不支持显式覆盖为 null。
- **插件注册作用域**：插件按 内置 → 旧 API 适配器 → 容器 `runtime.plugins()`（`ContextHitlRuntimeContext` 收集
  `HitlAgentPlugin` Bean）→ Agent 级 → Session 级 合并，同名后者覆盖并移尾；`agent.plugins(...)`/`addPlugin(...)` 写入
  共享 `HitlAgent` Bean 后对所有请求生效，请求级插件必须使用 Session 级（transient，随请求丢弃）。插件变换/决策类异常
  默认 fail-fast 并进 error 路径发射 `ECHO_ERROR`，需忽略时覆写 `failOpen()` 返回 `true`；观察类钩子异常被隔离并发射
  `plugin [<name>] error on action: ...`。
- **线程池生命周期**：工具线程池复用基座 `HitlAgent.SHARED_TOOL_POOL`（不随请求关闭）；`AgentChatService` 自有的
  `driverPool` 在 Spring 销毁时关闭；新增共享线程池需统一生命周期管理。
- **工具对 `ToolCallContextHolder` 的隐性依赖**：驱动前注入、finally 清理，避免线程复用污染或 NPE。
- **多轮流式的前端复杂度**：明确「轮次定稿（`assistant_done`）/新建占位」时序，避免重复或丢失消息；`[DONE]` 仅作收尾。
- **临时 ActiveRun 并发安全**：注册/注销用 `ConcurrentHashMap` + 同一实例校验；`/interject` 仅运行中受理，
  运行态判定与入队在 `session.computeResult(...)`（会话互斥锁）内完成；`/stream` 同 sessionId 单飞拒绝。
- **资源释放**：SSE `complete()/completeWithError()`；`restTemplate` 读取流与临时文件句柄 try-with-resources；
  驱动线程中断状态复位。
- **安全**：所有输入（sessionId、fileUrl、摘要字段、baseUrl）做格式校验与 SSRF/路径穿越防护；不记录 apiKey / cert 等敏感信息；
  上传文件大小与文本解析大小限制；`/tmp-file/upload` 摘要字段名为 `md5`，实际校验算法为 SHA-256。
