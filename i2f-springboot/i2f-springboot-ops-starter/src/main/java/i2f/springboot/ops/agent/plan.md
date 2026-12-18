# Agent 模块实施计划（HitlAgent 基座复刻 OpenAi Ops）

> 目标：在**不修改 HitlAgent 基座源码**的前提下，以 `HitlAgent` + `HttpOpenAiStreamAiModel` 为基座，
> 完整复刻 `OpenAiOpsController` 及 `assets/ops/open-ai` 前端的全部能力，遵守 ops 加密链路（SM2/SM3/SM4）。
> 所有产物（Java 代码、resources 资源、文档）均落在 `i2f.springboot.ops.agent` 包及 `assets/ops/agent` 目录下。
> 用户验证通过后，逐步替代 `openai` 包，最终完全下线。
>
> **架构决策（已采纳）**：**每次 `/stream` 请求临时构建一个新的 `HitlAgent` 实例**（配置本次模型 + 共享依赖），
> 请求结束即丢弃；服务端**不跨请求保存会话状态**，历史消息由前端全量携带重建。仅在单次请求的流式驱动期间
> 保留临时 `ActiveRun` 上下文，用于支持 `/interject`（运行中插话）与 `/cancel`（取消）。
>
> **基座同步（feature.md 最后一次提交 `de74eca89` 之后，含本轮工作区调整）**：基座已提供 `HitlAgent.SHARED_TOOL_POOL`、
> `HitlAgentSession.extensions/cache`、`HitlRuntimeContext` 运行期依赖上下文（`DefaultHitlRuntimeContext` +
> `DelegatingHitlRuntimeContext`，取代 `HitlModelFactory`/`HitlAgentContext.modelFactory`），并统一了
> `RecycleTools`/`RagEmbeddingCache`/`DynamicToolLoaderTools` 等工具类；agent 侧适配已同步（详见 `feature.md` 第六节）。

---

## 1. 总体架构

### 1.1 模块划分

```
i2f/springboot/ops/agent/
├── plan.md                          // 本实施计划
├── todo.md                          // 待办与进度
├── feature.md                       // 基座改造方式 + openai 包复用改造方式（重点文档）
├── controller/
│   ├── AgentOpsController.java      // 统一入口：菜单、页面、模型/临时文件/标签/异步任务/SSE 对话/插话/取消
│   └── AgentTtsOpsController.java   // TTS 适配端点（复用 openai TTS 能力）
├── data/
│   ├── AgentOperateDto.java         // 继承 OpenAiOperateDto，扩展 sessionId/summaryNeedContinue/autoApprovalToolTags
│   └── AgentEventTypes.java         // 新增事件类型常量（复用 OpsOpenAiConsts 旧常量）
├── service/
│   ├── AgentChatService.java        // 核心编排：/stream -> 临时 Agent 构建 -> 种子转换 -> 驱动 -> SSE -> 清理
│   ├── AgentActiveRunRegistry.java  // 运行期临时注册表：sessionId -> AgentActiveRun（仅驱动期间存在）
│   ├── AgentActiveRun.java          // 一次请求的活跃运行上下文（agent/session/driverThread/writer/扩展状态）
│   ├── AgentModelFactory.java       // 根据 meta(baseUrl/apiKey)+model 构建修正版流式模型（注入会话级 HitlRuntimeContext）
│   ├── AgentContextMapper.java      // AgentOperateDto -> HitlAgentContext（开关/限额/审批策略/回收/LRU）
│   └── AgentApprovalStrategy.java   // 对齐前端 autoApprovalToolTags / enableFullAccess 语义的审批策略
├── support/
│   ├── AgentMessageConverter.java   // 前端消息(OpenAiMessageVo/Ai 消息) <-> HitlMessage 双向转换
│   ├── AgentEventBridge.java        // HitlAgent 事件 -> 旧前端协议事件（加密/明文信封 + attrs.type）
│   ├── SseSecureWriter.java         // SSE 安全写出（加密/明文、[DONE]、错误、连接断开保护）
│   ├── AgentToolContextAdapter.java // ToolCallContextHolder 旧上下文注入/采集（sessionRecordsMap/memoryBucket 等）
│   ├── AgentToolManagerWrapper.java // 包装 ToolManager：按请求开关过滤 + 工具返回结果拦截（附件/异步任务）
│   └── AgentPromptInjector.java     // Truth/Memories/LoopEngineering/AgentsMarkdown 等系统提示注入与回显
└── util/
    └── AgentJsonUtil.java           // 统一 JSON 转换（复用 ObjectMapper / Json2Serializer）
```

前端资源：

```
resources/assets/ops/agent/
├── index.html                       // 复制自 open-ai，改造协议与路径
├── index.css
├── role-config.json
├── js/{index,transfer-mixins,store-data-mixins,markdown-*,broadcast-*,lang-editor-*}.js
└── roles/**                         // 原样复用
```

### 1.2 与 openai 包的关系

- `agent` 包**引用** `openai` 包中的 DTO、工具、异步任务、临时文件、TTS 等能力，不复制代码（减少重复）。
- 前端 `assets/ops/agent` 复制自 `assets/ops/open-ai`，仅改造与本模块协议相关的部分，离线三方库继续引用 `../lib/**`。
- 后续替代阶段再把被引用的 openai 类迁入 agent 或公共包（见 `feature.md` 第 4 节）。

---

## 2. 后端接口设计

统一前缀：`@RequestMapping(OpsConsts.SPEL_BASE_URL + "/agent")`（默认 `/ops/agent`）。
控制器条件：`@ConditionalOnExpression("${i2f.springboot.ops.agent.enable:false}")`（独立于 open-ai 开关），
`@ConditionalOnClass(RestTemplate.class)`，实现 `IOpsProvider`。

| 端点                   | 方法   | 说明                                                           | 复用来源                     |
|----------------------|------|--------------------------------------------------------------|--------------------------|
| `/`                  | GET  | 转发 `./index.html`                                            | 旧控制器同逻辑                  |
| `/models`            | POST | 解密请求后 GET `{baseUrl}/models`，Bearer apiKey，返回 data 列表        | 复制旧逻辑                    |
| `/tmp-file/upload`   | POST | MultipartFile + OpsSecureDto，MD5 校验，`TmpFileTools.saveFile`  | 复用 `TmpFileTools`        |
| `/tmp-file/download` | POST | 下载临时文件；`parsedText=true` 时文本解析并追加 `.parsed.txt`              | 复用旧逻辑                    |
| `/tmp-file/inline`   | GET  | inline 预览；Office 格式经 `OfficeFormatUtil.convertOfficeFile` 转换 | 复用 `OfficeFormatUtil`    |
| `/tool/tags`         | POST | 返回全部工具标签（`TreeSet`）                                          | 复用旧逻辑                    |
| `/async/task/query`  | POST | 查询 `AsyncTaskDispatcher` 任务状态                                | 复用 `AsyncTaskDispatcher` |
| `/stream`            | POST | SSE 主入口（5 分钟超时）：每次请求**临时构建** `HitlAgent`，全量消息重建并驱动           | 新建实现                     |
| `/interject`         | POST | 运行中插话：查活跃运行上下文 → `agent.appendMessage` 入队，立即返回               | 新增                       |
| `/cancel`            | POST | 取消当前运行：对驱动线程 interrupt，基座识别为 interrupted                     | 新增                       |
| `/tts/qwen/generate` | POST | 千问 TTS 生成（复用 openai TTS）                                     | 复用 openai                |
| `/tts/server/speak`  | POST | 服务端 TTS 播放（复用 openai TTS）                                    | 复用 openai                |

### 2.1 加密链路

- 请求：`POST` body 为前端 `OpsSecureTransfer.send(req)` 产出的 `OpsSecureDto`
  ，后端 `transfer.recv(dto, AgentOperateDto.class)` 解密。
    - `/tmp-file/upload`：`Multipart` 中携带 `OpsSecureDto` 字段（与旧控制器保持一致）。
- 响应：`OpsSecureReturn<OpsSecureDto>`（`transfer.success(obj)` 加密 / `OpsSecureReturn.success(obj)` 明文均可，保持旧控制器语义）。
- SSE 每条事件：
    - 加密输出（`req.encryptOutput=true`）：
      `OpsSecureReturn<OpsSecureDto>`，其中 `data = transfer.send(payloadObject)`，`attrs.type = 事件类型`。
    - 明文输出：`OpsSecureReturn<OpsSecureDto>`，其中 `data` 直接是 JSON 字符串（旧控制器经由 `encryptOutput?` 分支处理：
      `OpsSecureReturn.success(jsonString)` 或 `transfer.success(obj)`）。
    - 具体与旧实现的 `echoJsonMessage` 完全对齐，保证前端 `handleChunk` 无需改动基础解析逻辑。
- 流结束：发送 `data === "[DONE]"` 的信封（加密时 `transfer.success("[DONE]")`
  ；明文时 `OpsSecureReturn.success("[DONE]")`）。

---

## 3. 请求驱动模型（每请求临时实例）

### 3.1 核心原则

- **不上服务端长期会话表**：不按 sessionId 持有 `HitlAgent` / `HitlAgentSession`；每次 `/stream` 请求重新构建。
- **无跨请求服务端状态**：历史消息、`sessionRecordsMap`、`recycleMap`、`lruToolNames`、`truthContent`、`memoryBucket`、
  `webjsToolResults`、`toolApprovalList` 等全部由前端随请求携带（与旧控制器无状态语义一致）。
- **运行期上下文分层**：基座 `HitlRuntimeContext` 统一承载
  `model/toolManager/ragWorker/skillsTools/jsonSerializer/toolPool/embeddingCache`
  （全部无参获取方法）。`HitlAgent.runtimeContext` 为 Agent 自身上下文（优先注入基座 `AiToolsAutoConfiguration` 的
  `DefaultHitlRuntimeContext` Bean，未注册时使用 `HitlAgent` 内建默认实例）；`HitlAgentSession.runtimeContext`
  （transient）为会话级覆盖，
  `HitlAgent.resolveRuntime(session)` 规则为 Session 优先，否则 Agent 自身。
- **共享重资源，避免泄漏**：临时 `HitlAgent` 必须复用共享依赖，不得额外新建线程池：
    - `toolManager`（包装后的 `AgentToolManagerWrapper`）；`DynamicToolLoaderTools`/`RecycleTools` 优先复用基座
      `AiToolsAutoConfiguration` 自动配置的 Bean（未注册时由包装器本地补齐）；
  - `toolPool`：基座 `DefaultHitlRuntimeContext` 默认指向进程级共享 `HitlAgent.SHARED_TOOL_POOL`（`cpus*2+2` 核心/
    `cpus*4+2`
    最大/队列 512），临时 agent 不显式 `setToolPool`；
  - `embeddingCache`：默认 `null`，由 `DefaultHitlRuntimeContext.embeddingCache()` 懒创建进程级共享单例
    （基座 `RagEmbeddingCache`，ops 旧同名类已删除），用于技能/工具语义推荐；
    - `jsonSerializer`、`restTemplate`、`objectMapper`。
- **模型按请求构建、会话级隔离**：`AgentModelFactory.create(req)` 直接构建本次请求的修正版流式模型；创建 session 后以
  `DelegatingHitlRuntimeContext(agent.getRuntimeContext())` 包装 Agent 自身上下文，调用 `withModel(...)`/
  `withToolManager(...)`
  （及按需 `withRagWorker/withSkillsTools`）并 `session.setRuntimeContext(...)`；基座 `HitlModelInvoker.effectAiModel`
  每轮推理通过
  `agent.resolveRuntime(session).model()` 获取，请求结束随 session 丢弃。
- **委托覆盖规则**：`DelegatingHitlRuntimeContext` 不设 override 标志字段，每个无参 getter 均为「本类字段非空用本类的，否则委托
  parent」。
- **上下文按请求创建**：`AgentContextMapper.map(req)` 构建新 `HitlAgentContext`（含审批策略等，不含模型配置）。
- **会话扩展按请求写入**：创建临时 session 后通过 `session.extension` 写入请求级扩展键（见 3.3 第 6 步）。
- 请求处理完成（含异常）即丢弃临时 agent/session，可被 GC 回收。

### 3.2 运行期临时 ActiveRun 注册表

> 仅用于在**单次 `/stream` 请求的流式驱动期间**支持 `/interject` 与 `/cancel`；请求结束（finally）立即注销。

- `AgentActiveRunRegistry`：`ConcurrentHashMap<String, AgentActiveRun>`，key 为前端 `sessionId`（若请求未带则生成临时 id）。
- 同一 `sessionId` 已有活跃运行（`isRunning`）时，新的 `/stream` 请求直接拒绝（返回错误信封），前端本身单飞保护。
- `AgentActiveRun`：
    - `sessionId`
    - `HitlAgent agent`（本次请求临时实例）
    - `HitlAgentSession session`
    - `volatile Thread driverThread`（驱动线程，用于 `/cancel`）
    - `volatile SseSecureWriter writer`（当前 SSE 写出器，用于 `/interject` 回显）
    - `volatile boolean running`
    - 请求级扩展状态：`OpenAiOperateDto req`（含 `sessionRecordsMap`/`recycleMap`/`truthContent` 等引用）、
      `AtomicBoolean hasAttachFiles`、`CopyOnWriteArrayList<FileAttachMessage> toolFileMessages`、
      `CopyOnWriteArrayList<AsyncTaskMessage> asyncTaskMessages`、`AtomicBoolean usageEmitted` 等。
- 注销：`/stream` 处理 finally 中 `registry.unregister(sessionId, run)`（仅当仍是同一实例）。

### 3.3 每轮 `/stream` 处理流程（统一重建）

1. **解密与校验**：
    - `req.meta.baseUrl`、`req.meta.apiKey`、`req.completion.model` 必填；
    - `completion.messages` 非空、消息数量上限（如 2000）、单条文本长度上限；
    - `sessionId` 若存在需符合 `^[A-Za-z0-9_-]{1,128}$`，否则生成临时 UUID。
2. **准备请求级上下文**：
    - `toolFileMessages` / `asyncTaskMessages` / `recycleMap`（复制 `req.recycleMap`，过滤 null key/value 并回写 `req`）；
    - `HttpServletToolContextUtil.fillToolContext(request)` 与 `ToolCallContextHolder`（在驱动线程内再次注入）；
    - `MemoryTools.setMemoryBucket(req.getMemoryBucket())`；
    - `sessionRecordsMap = SessionRecordTools.replaceAllInContextHolder(req.getSessionRecordsMap())`（并回写 req）。
3. **构建临时 `HitlAgent`**：
    - `AgentContextMapper`（开关/限额/审批策略/回收/LRU，`maxLruToolsCount` 需加固定工具数）；
    - `createAgent()` 创建临时 `HitlAgent`，优先注入基座默认 `HitlRuntimeContext` Bean（未注册时使用内建
      `DefaultHitlRuntimeContext`）；不直接设置 `agent.model`/`toolManager`；
    - 共享依赖保持基座默认：`toolPool` 指向 `SHARED_TOOL_POOL`，`embeddingCache` 走懒创建共享单例。
4. **全量消息 → 种子 `HitlMessage`**（`AgentMessageConverter`）：
    - 逐条转换 `completion.messages` 中标准消息（user/system/assistant/tool）；忽略 `echo_*`/`request_tool` 等展示项；
    - user 附件走旧逻辑：`enableVisionImage` 时图片压缩 + base64 data-url → `UserMessage.files` + `<upload_files>` 文本；
    - assistant 保留 `content`、`reasoning_content`（原始树读取，DTO 无该字段）、`tool_calls`；
    - tool 保留 `tool_call_id` 与 `content`；
    - `hasAttachFiles` 在存在用户附件时置 true。
5. **系统提示注入**（`AgentPromptInjector`，对齐旧控制器顺序与条件）：
    - 注入条件：最后一个标准消息为 user/system，或 30% 概率随机；
    - 依次：SessionRecord（`enableTools` 且 map 非空）→ Truth（`enableTruth` 且 content 非空，补 `# 关键事实\n\n`）→
      AgentsMarkdown（`enableAgentsMarkdown`）→ LoopEngineering（`enableLoopEngineering`）→ TruthStore
      prompt（`enableTruth`）→
      技能清单（`enableSkills`）→ 动态工具提示（`enableTools && enableLruTools && mcpProviderTools != null`）；
    - 每条以 `completion.messages.add(0, system)` 等价的头部插入顺序写入种子消息头部，并通过 `SseSecureWriter` 实时发送旧协议事件
      （`echo_system_inject`/`echo_truth_content`/`echo_truth_prompt`/`echo_loop_engineering`/`echo_skill`/`echo_dynamic_tool`）；
    - 技能语义推荐、工具语义推荐、意图识别推荐由基座 `HitlContextInjector` 承担（对应事件见第 4 节映射）；
      旧 `echo_tool_intent_recommend` 如需完全复刻，按 `feature.md` B-05
      处理（本次先走基座推荐并将推荐名写入 `session.lruToolNames` 头部）。
6. **创建 session 并预置状态**：
    - `HitlRequest seedReq = new HitlRequest(); seedReq.setMessageList(seedMessages);`
    - `HitlAgentSession session = agent.createSession(seedReq, ctx);`
   - 写入 `session.extensions` 请求级扩展键：`agent.sessionId`（会话标识）、`agent.action`（前端动作）、
     `agent.model`（模型名）、`agent.sessionRecordsMap`（与工具上下文中 sessionRecordsMap 共享同一实例）；
     不写入 apiKey 等敏感信息；
   - 会话级运行期上下文：`session.setRuntimeContext(buildSessionRuntime(agent, toolWrapper, req))`，以
     `DelegatingHitlRuntimeContext(agent.getRuntimeContext())` 仅覆盖请求级 `model`（`AgentModelFactory.create(req)`）与
     `toolManager`（`toolWrapper`），以及按需 `ragWorker`/`skillsTools`；
    - 设置 `session.recycleMap`（过滤 null 的并发 Map，来自 `req.recycleMap`）；
    - 设置 `session.lruToolNames`：请求 `lruToolNames` 去重 + 固定工具名前置（见 5.4 / feature B-09）；
    - `webjsToolResults` → `session.toolPreCalledResultList`（`HitlToolPreCalledResult{id=tool_call_id, content}`）；
    - 预置插话（若 `req.interject` 存在且 `action != "summary-history"`）：作为 pending 消息由 `append` 入队。
7. **注册 ActiveRun 并驱动**（在独立线程池执行，事件经 `AgentEventBridge` 写 SSE）：
    - 驱动线程内重新注入工具上下文（`req`、`sessionRecordsMap`、`RecycleTools.setRecycleMap(recycleMap)`、`memoryBucket`
      、HTTP 头/参数等）；
    - 分支：
        - **审批回填**（`req.toolApprovalList`
          非空）：构造 `List<HitlToolCallApproval>`（`tool_call_id→id`、`reject`、`rejectReason`），
          调用 `agent.resolveApproval(session, approvals)`（内部写入 `session.toolCallApprovalList` 并 `resume`）；
          首轮 `inferRound` 的 `HitlToolCallExecutor` 会执行末尾 `assistant(tool_calls)` 对应工具（拒绝项返回拒绝文案），随后自动推理。
        - **总结轮**（`action == "summary-history"`）：按普通对话处理（末尾总结提示 user 消息作为普通 `UserMessage`），忽略
          interject。
        - **普通请求/插话预置**：若有待投递插话，使用 `agent.append(session, interjectReq)`（入 pending
          后同步驱动）；否则 `agent.resume(session)`。
    - 基座 `runGenerateLoop` 自动完成多轮「推理 → 审批 → 工具执行 →
      再推理」，直到 `finish / approval / limited / interrupted / error`。
8. **驱动结束收尾**：
    - 回显：`echo_session_records_map`（若 `sessionRecordsMap` 非空）、`echo_truth_sync`（`enableTruth`
      时，含最新 `req.truthContent`）、
      `echo_attach_files`
      （工具返回附件，`toolFileMessages`）、`echo_async_tasks`（`asyncTaskMessages`）、`echo_recycle_map`（`!recycleMap.isEmpty()`）、
      `echo_lru_tools`、`echo_request_payload`（`enableEchoRequestPayload`）——其中基座已发的事件在桥接层转发，避免重复；
    - 发送 `[DONE]` 并 `emitter.complete()`；
    - `session.runStatus` 为 `approval` 时审批事件已通过 `ACTION_APPROVAL_REQUIRED → action_approval_required`
      下发；不保留服务端状态；
    - `error` 时确保错误信封（`ECHO_ERROR` / `session.errorMessage`）已发；
    - finally：注销 ActiveRun、清理 `ToolCallContextHolder` 旧键、复位线程中断状态。

### 3.4 审批流程（跨请求重建）

1. 请求 1：模型返回 `assistant(tool_calls)`，基座 `onToolCallsApproval` 判定需审批 → 暂停 `approval`，
   发 `ACTION_APPROVAL_REQUIRED`（data=`{toolCalls, approvals}`）→ 适配层转发 `request_tool` 与 `action_approval_required`
   后结束流，临时实例丢弃。
2. 前端弹窗确认/拒绝 → 请求 2：全量 `completion.messages`（末尾仍是 `assistant(tool_calls)`）+ `req.toolApprovalList`。
3. 适配层：临时新建 `HitlAgent` + 种子 session + `agent.resolveApproval(session, approvals)`；
   基座执行工具（拒绝项生成 `call tool error! class java.lang.IllegalStateException: user reject tool execute[, reason is : xxx]`）→
   自动继续推理。

> 说明：基座 `HitlToolCallExecutor` 末尾（模型返回后）才清空 `toolCallApprovalList` / `toolPreCalledResultList` 容器内容，
> 因此种子创建后、`resume` 前预置的审批/预执行数据在 `executeCall` 时始终有效。

### 3.5 总结轮（summary-history）

- 与普通对话**完全一致**：前端全量消息末尾附带总结提示 user 消息，后端按普通 `UserMessage` 输入驱动推理；
- **不启用**基座 `HitlMessage.fromSummary` / `HitlRequest.Action.summary` / `ACTION_SUMMARY_DONE`；
  因此 `summary_done` 暂停态与 `action_summary_done` 事件均不产生；
- 后端仅遵循旧控制器语义：`action == "summary-history"` 时忽略 `interject`；
- 前端沿用现有 `options.action == 'summary-history'` 本地归档逻辑（保留首条 user 前消息、紧随 system、最后 truth、最后
  user、摘要 assistant），
  `summaryNeedContinue` 仅前端用于后续追加 `continue` 消息发起下一轮 `/stream`。

### 3.6 插话与取消

- `/interject`（POST 加密信封，携带 `sessionId` + 插话消息）：
    1. 校验 `sessionId`，查 `AgentActiveRunRegistry` 得到活跃 `AgentActiveRun`（要求 `running=true`）；
    2. 将插话消息转换为 `HitlMessage`（user 复用 `AgentMessageConverter`，含附件处理；保持原始 `OpenAiMessageVo`
       与 `HitlMessage` 映射以便回显）；
    3. `agent.appendMessage(session, hitlMsg)`（运行中只入队立即返回；基座在安全边界检查 `isInterjectSafeBoundary` 后投递）；
    4. 基座投递时发 `ECHO_INTERJECT`（data=HitlMessage）→ `AgentEventBridge` 用映射表找回原始 `OpenAiMessageVo` → 写当前
       SSE（`echo_interject`）；
    5. 非运行态（无活跃 run）：返回明确提示，前端回退走普通 `/stream`（将插话作为新消息发送）。
- `/stream` 请求中若仍携带旧 `interject` 字段：在驱动前将其转为 `HitlMessage` 预置 pending 后驱动，由基座在安全边界投递并回显。
- `/cancel`（POST 加密信封，携带 `sessionId`）：
    1. 查活跃 run；2. `run.driverThread.interrupt()`（基座 `runGenerateLoop` 下轮检查 `isInterrupted()` 置 `interrupted`
       返回）；
    3. 驱动线程 finally 复位中断状态（`Thread.interrupted()`）；返回结果提示。

### 3.7 驱动线程

- `/stream` 返回 `SseEmitter`（5 分钟超时），驱动逻辑放共享线程池（`CompletableFuture.runAsync`）。
- 驱动线程同步执行 `agent.resume/resolveApproval/append`，事件同步回调 `AgentEventBridge` → `SseSecureWriter` 串行写 SSE。
- 客户端断开导致 SSE 写失败：捕获并标记 writer 失效，停止继续写但不强杀驱动（避免半途状态）；日志只记录 sessionId/阶段，不记录密钥。
- 基座内部工具并发使用共享 `toolPool`（`HitlToolCallExecutor` 通过 `agent.getToolPool().submit`
  ），工具线程上下文由 `ToolCallContextHolder.copyOf()` 传播。

---

## 4. 事件映射表（基座 → 前端协议）

| HitlAgentEventType         | 前端 attrs.type              | 前端 data 结构（兼容旧）                                            | 说明                                                              |
|----------------------------|----------------------------|------------------------------------------------------------|-----------------------------------------------------------------|
| `ECHO_PROGRESS`            | `echo_progress`            | `String`                                                   | 驱动阶段进度                                                          |
| `ECHO_SYSTEM_INJECT`       | `echo_system_inject`       | `OpenAiSystemMessage`                                      | 技能推荐/主动 RAG/系统注入                                                |
| `ECHO_SKILL`               | `echo_skill`               | `OpenAiSystemMessage`                                      | 技能清单                                                            |
| `ECHO_DYNAMIC_TOOL`        | `echo_dynamic_tool`        | `OpenAiSystemMessage`                                      | 动态工具 SYSTEM_PROMPT                                              |
| `DEFINITION_TOOL`          | `definition_tool`          | `OpenAiToolDefinitionDto`                                  | 工具定义（name/description/parameterNames/tags/bindClass/bindMethod） |
| `ECHO_ASSISTANT_DELTA`     | `assistant`                | `OpenAiCompletionChunkRespDto`（delta 结构）                   | content / reasoning_content / tool_calls 增量                     |
| `ASSISTANT`                | `assistant_done`（新增）       | `{assistant: OpenAiAssistantMessage(含 tool_calls), usage}` | 每轮完整助手消息，前端定稿当前占位并准备下一轮                                         |
| `REQUEST_TOOL`             | `request_tool`             | `RequestOpenAiToolMessage`                                 | 工具调用请求（前端展示）                                                    |
| `ECHO_TOOL`                | `echo_tool`                | `EchoOpenAiToolMessage`                                    | 工具结果回显（旧前端去重插入）                                                 |
| `TOOL`                     | `tool`                     | `OpenAiMessageVo{type:"tool", tool: OpenAiToolMessage}`    | 工具结果消息入历史                                                       |
| `ECHO_INTERJECT`           | `echo_interject`           | `OpenAiMessageVo`（原始用户消息结构）                                | 插话投递回显                                                          |
| `ECHO_LRU_TOOLS`           | `echo_lru_tools`           | `List<String>`                                             | 最终暴露工具名                                                         |
| `ECHO_RECYCLE_MAP`         | `echo_recycle_map`         | `Map<String,String>`                                       | 回收引用映射                                                          |
| `ECHO_REQUEST_PAYLOAD`     | `echo_request_payload`     | 兼容对象（OpenAI completion 结构或 AiRequest JSON）                 | 请求载荷调试回显                                                        |
| `ECHO_USAGE`（基座预留未发）       | `echo_usage`               | `{prompt_tokens,completion_tokens,total_tokens}`           | 适配层在 `ASSISTANT` 事件时从 `HitlMessage.assistant.usage` 补发          |
| `ECHO_ERROR`               | 错误信封                       | `OpsSecureReturn.error(msg)`                               | 异常输出                                                            |
| `ACTION_APPROVAL_REQUIRED` | `action_approval_required` | `{toolCalls:[...], approvals:[...]}`                       | 审批暂停；前端弹窗/审批列表                                                  |
| `ACTION_RUN_STATUS`        | `action_run_status`        | `String`                                                   | 运行状态变化（前端安全忽略/状态展示）                                             |
| （结束）                       | 无（普通信封）                    | `"[DONE]"`                                                 | 流结束标记（加密/明文与旧一致）                                                |

补充说明：

-
基座 `ECHO_LRU_TOOLS`/`ECHO_RECYCLE_MAP`/`ECHO_REQUEST_PAYLOAD`/`ECHO_SKILL`/`ECHO_DYNAMIC_TOOL`/`ECHO_SYSTEM_INJECT`/`DEFINITION_TOOL`
已由 `HitlContextInjector`/`HitlHistoryCompactor` 等发出，桥接层直接转换透传，**适配层不重复补发**；
- 基座不产生、由适配层补发并直接写 SSE 的事件：
  `echo_truth_prompt` / `echo_truth_content` / `echo_truth_sync`、`echo_loop_engineering`、`echo_session_records_map`、
  `echo_attach_files`、`echo_async_tasks`、`echo_tool_intent_recommend`（可选）；
- `ACTION_SUMMARY_DONE` 本次流程不触发（不使用基座 summary 机制）；若桥接收到仍转发 `action_summary_done` 后结束流。

---

## 5. 消息与数据转换设计

### 5.1 前端消息 → HitlMessage（入参，全量种子）

输入类型：`List<OpenAiMessageVo>`（`completion.messages`）。每项形如
`{ type, hidden, user:{role,content}, assistant:{role,content,reasoning_content?,tool_calls?}, system:{role,content}, tool:{role,tool_call_id,content} }`。

- `user`：
    - 文本 → `UserMessage(content)`；
    - 附件：消息项 `attachFiles`；`enableVisionImage` 时图片（.png/.jpg/.jpeg/.webp/.bmp）压缩后 base64 data-url
      写入 `UserMessage.files`（`AiFile`）；
      其余附件按旧逻辑仅在 `enableVisionImage` 时收集 `filesList`
      并追加 `\n\n<upload_files>\n{prettyJson}\n</upload_files>` 文本；
    - **保留旧行为**：`filesList` 为空时（如未开启 vision 或仅文本附件）仍按旧代码路径判断是否追加（仅当存在 attachFiles 时）。
    - `OpenAiAssistantMessage` 没有 `reasoning_content` 字段，`AgentMessageConverter` 采用 `ObjectMapper` 树解析原始消息。
- `assistant`：`content` → `text`；`reasoning_content` → `thinking`；`tool_calls` → `List<ToolCallRequest>`
  （id/name/arguments）。
- `tool`：`tool_call_id` + `content` → `ToolMessage(id=tool_call_id, text=content, request=匹配 ToolCallRequest)`。
- `system`：`SystemMessage(content)`。
- 其余非标准类型（`echo_*`、`request_tool` 等展示消息）忽略。
- 校验：消息数量上限（如 2000）、单条文本长度上限（如 2MB）。

### 5.2 Hitl 事件 → 前端协议（出参）

- `ECHO_ASSISTANT_DELTA` → `OpenAiCompletionChunkRespDto` 形态（type=`assistant`）：
  `{ id:"chatcmpl-agent", object:"chat.completion.chunk", model, choices:[{index:0, delta:{role:"assistant", content, reasoning_content, tool_calls:[{index,id,type:"function",function:{name,arguments}}]}, finish_reason}], usage? }`。
- `ASSISTANT` → `assistant_done`：`{type:"assistant_done", assistant: OpenAiAssistantMessage(content, tool_calls), usage: OpenAiCompletionUsage}`；
  若 `usage` 非空且本轮尚未发送 usage，补发 `echo_usage`（`{prompt_tokens, completion_tokens, total_tokens}`）。
- `REQUEST_TOOL` → `RequestOpenAiToolMessage`（`call` 的 OpenAI
  形态 + `content:"call_id=...\nfunction_name=...\narguments=..."`）。
- `ECHO_TOOL` → `EchoOpenAiToolMessage`；`TOOL` → `OpenAiMessageVo{type:"tool", tool: OpenAiToolMessage}`。
- 工具消息与请求消息的 `role`/字段名与旧控制器完全一致（前端展示与去重依赖）。
- 工具结果回显去重：前端已有去重逻辑，适配层每次结果都发送即可。
- `ECHO_INTERJECT`：桥接层用运行期间维护的 `HitlMessage -> OpenAiMessageVo` 身份映射（`IdentityHashMap`）找回原消息转发；找不到时由
  `HitlMessage.toAiMessage()` 转换兜底。

### 5.3 工具上下文适配（复用旧工具的关键）

旧 openai 工具（`SessionRecordTools`、`LoopEngineeringTools`、`TruthStoreTools`、`MemoryTools`、`WebjsTools`、`TmpFileTools`
等，以及基座 `RecycleTools`）依赖 `ToolCallContextHolder` 中的旧键和 `HttpServletToolContextUtil`。基座
`HitlAgent.prefillToolCallContextHolder` 只注入 `request/ctx/modelReq/session` 四个键。

适配层在每次 `/stream` 请求驱动前（驱动线程内、调用 `agent.resume/append/resolveApproval` 之前）注入工具上下文：

- `HttpServletToolContextUtil.fillToolContext(currentRequest)`；
- `ToolCallContextHolder.put("req", 当前 AgentOperateDto)`（`OpenAiOperateDto` 父类可满足旧工具读取）；
- `SessionRecordTools.replaceAllInContextHolder(sessionRecordsMap)` 及 `SessionRecordTools.TOOL_CONTEXT_KEY`；
- `RecycleTools.setRecycleMap(recycleMap)`：基座 `RecycleTools.CONTEXT_KEY_RECYCLE_MAP` 上下文键，传入与
  `session.recycleMap` 相同的 Map 实例（基座 `HitlHistoryCompactor.recycleHistory` 回收时也会写入该上下文键，
  基座 `RecycleTools.ref_content` 从此读取）；
- `MemoryTools.setMemoryBucket(req.getMemoryBucket())`；
- `recycleMap`/`lruToolNames`/`webjsToolResults` 同步到 session；
- `/interject` 的 `appendMessage` 在请求线程执行，需保证该线程上下文同步（或仅入队，由驱动线程安全边界消费；drainPendingMessages
  时工具尚未执行，pending 消息投递仅写 messageList，不依赖 req，故此路径安全）。

驱动结束（finally）后：

- 读取本次 `sessionRecordsMap` 变化并通过 `echo_session_records_map` 回传；
- 读取 `req.truthContent` 变化（`TruthStoreTools.store_truth` 会 `req.setTruthContent`）发 `echo_truth_sync`；
- 清理当前线程 `ToolCallContextHolder` 的旧键（避免线程复用污染）。

> 实现阶段需逐一核对 `openai/tool/impl/*` 对 `ToolCallContextHolder`
> 的键依赖（重点：SessionRecordTools、RecycleTools、LoopEngineeringTools、TruthStoreTools、WebjsTools、AgentTools、MemoryTools）。

### 5.4 工具过滤与固定工具

- 复用旧控制器 `filterRequestTools`
  语义：按 `enableTools/enableMemories/enableTruth/enableSkills/enableRags/enableLruTools/enableRecycle*` 过滤绑定类。
- `AgentToolManagerWrapper implements ToolManager` 包装注入的 `ToolManager`：
    - `listTools()` 基于当前请求开关过滤（依据工具的 `ToolRawDefinition.bindClass`
      等原始定义）；包装层构造时绑定当前请求；
    - `callTool()` 委托原始 `ToolManager`，并拦截 `FileAttachMessage` / `AsyncTaskMessage` 等特殊结果：
      收集到 ActiveRun 扩展状态，返回其 `content` 文本；
    - 本地工具按基座最新统一类构建：`DynamicToolLoaderTools`（替代旧 `McpProviderTools`）与基座 `RecycleTools`
      （ops 旧同名 `RecycleTools` 已删除）；`AgentChatService` 通过 `@Autowired(required=false)` 注入
      `AiToolsAutoConfiguration` 默认注册的两个 Bean 并传给包装器复用，未注册时由包装器本地补齐同名工具实例。
- 固定工具集合（旧逻辑不被 LRU 裁剪）：`DynamicToolLoaderTools.toolNames()`、`SessionRecordTools.toolNames()`、
  `hasAttachFiles` 时 `TmpFileTools.toolNames()`、`enableTruth` 时 `TruthStoreTools.toolNames()`、`enableMemories`
  时 `MemoryTools.toolNames()`、
  `RecycleTools.toolNames()`（基座类）、`enableLoopEngineering` 时 `LoopEngineeringTools.toolNames()`；
    - 绕过方案：请求驱动前把固定工具名前置写入 `session.lruToolNames`，并把 `ctx.maxLruToolsCount`
      设为 `前端 lruToolMaxSize + 固定工具数`（见 feature B-09）。

---

## 6. 配置映射（AgentOperateDto / OpenAiOperateDto → HitlAgentContext）

| 前端字段                                                                                                                                                              | HitlAgentContext                                                                                     | 说明                   |
|-------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------|----------------------|
| `enableTools`                                                                                                                                                     | `enableTools`                                                                                        | 工具总开关                |
| `enableSkills`                                                                                                                                                    | `enableSkills`；`enableSkillRecommend`                                                                | 技能开关                 |
| `enableRags`                                                                                                                                                      | `enableRags`；`enablePositiveRag`(false)                                                              | RAG 开关               |
| `enableLruTools`                                                                                                                                                  | `enableLruTools`                                                                                     | LRU                  |
| `lruToolMaxSize`                                                                                                                                                  | `maxLruToolsCount`（+ 固定工具数）                                                                          | 默认 20                |
| `enableToolRecommendByIntentRecognize`                                                                                                                            | `enableLruToolRecommend`（降级 embedding 推荐；意图识别见 feature B-05）                                         | 推荐策略                 |
| `enableEchoRequestPayload`                                                                                                                                        | `enableEchoRequestPayload`                                                                           | 请求载荷回显               |
| `enableMergedSystemMsg`                                                                                                                                           | `enableMergeTopSystemMessage`                                                                        | 合并置顶 system          |
| `enableRecycleToolMessage` + LastKeepCount/MinLength                                                                                                              | `enableRecycleToolMessage` / `recycleToolMessageLastKeepCount` / `recycleToolMessageMinLength`       | 默认 20/512            |
| `enableRecycleToolArgument` + LastKeepCount/MinLength                                                                                                             | `enableRecycleToolArgument` / `recycleToolArgumentLastKeepCount` / `recycleToolArgumentMinLength`    | 默认 15/512（旧表单）       |
| `enableFullAccess`                                                                                                                                                | `AgentApprovalStrategy`（全免）                                                                          | 全部免审批                |
| `autoApprovalToolTags`（扩展字段）                                                                                                                                      | 审批策略 `AgentApprovalStrategy`                                                                         | 前端自动审批标签             |
| `action`                                                                                                                                                          | `action == "summary-history"` 仅控制忽略插话                                                                | 不映射基座 summary action |
| `completion.model` / `meta.baseUrl` / `meta.apiKey`                                                                                                               | 会话级 `DelegatingHitlRuntimeContext.withModel(AgentModelFactory.create(req))`                          | 每请求构建模型、会话级隔离        |
| （请求级扩展信息）                                                                                                                                                         | `session.extensions`（`agent.sessionId` / `agent.action` / `agent.model` / `agent.sessionRecordsMap`） | 创建会话后写入，不写 apiKey    |
| `webjsToolResults`                                                                                                                                                | `session.toolPreCalledResultList`                                                                    | 预执行结果                |
| `recycleMap`                                                                                                                                                      | `session.recycleMap`                                                                                 | 回收映射同步               |
| `lruToolNames`                                                                                                                                                    | `session.lruToolNames`                                                                               | 同步（前置固定工具）           |
| `toolApprovalList`                                                                                                                                                | `resolveApproval(session, approvals)`                                                                | 审批回填                 |
| `sessionRecordsMap` / `memoryBucket` / `truthContent` / `enableTruth` / `enableMemories` / `enableLoopEngineering` / `enableAgentsMarkdown` / `enableVisionImage` | 请求级扩展状态 + 提示注入 + 工具上下文                                                                               | 见 feature.md 第 2 节   |

默认值：`maxHistoryCount` 基座默认 30，前端本地截断 50；适配层将 `maxHistoryCount` 设为 50（与前端一致），
`enableTruncateHistory=true`，`enableSummaryHistory=false`（总结由前端动作驱动，避免与前端归档冲突）。
`maxInferCount`/`maxToolCallCount` 保持合理上限（如
300/300）。`enableParallelToolCalls=true`，`enableAlignToolCallResultOrder=true`。

---

## 7. 前端改造清单（assets/ops/agent）

复制 `assets/ops/open-ai/**` → `assets/ops/agent/**`，然后修改：

1. **存储 key**：`ops:open-ai-chat:data` → `ops:agent-chat:data`（`index.html` 与 `js/store-data-mixins.js` 两处）。
2. **相对路径**：
    - `../open-ai/tmp-file/inline` → `../agent/tmp-file/inline`；
    - 全量 Grep 检查 `../open-ai`、`/open-ai` 字样并替换；三方离线资源路径 `../lib/**` 保持不变。
3. **请求扩展字段**：
    - `req.sessionId = session.sessionId`（每会话固定 id，用于 `/interject`/`/cancel` 定位运行中的 ActiveRun；无服务端会话状态）；
    - `req.autoApprovalToolTags = this.form.autoApprovalToolTags`（后端审批策略）；
    - `summary-history` 时 `req.summaryNeedContinue = !!options.needContinue`（仅兼容字段，后端不依赖）；
    - 每次 `/stream` 仍携带全量 `completion.messages`（现有前端本就如此）。
4. **流式事件处理（handleChunk）适配多轮**：
    - 现有单占位 `assistantMsg` 需支持多轮：增加“当前轮助手消息”指针，处理新增事件：
        - `assistant_done`：定稿当前轮助手消息（写入 `tool_calls`（来自事件）、usage），下一次 `assistant` delta 前创建新的助手占位；
        - `request_tool`：插入工具调用请求展示（替代原 `[DONE]` 时的本地回放，可去重兼容）；
        - `action_approval_required`：根据 `approvals` 构建 `form.toolApprovalList`
          并弹审批弹窗（仍可结合 `definition_tool` + `autoApprovalToolTags` 本地判定）；
        - `action_run_status`：可选状态更新（未知事件安全忽略）；
        - `[DONE]`：仅收尾；**不再**自动 `requestSessionContinue`（后端在同一请求内完成多轮工具循环，仅审批暂停会结束流）。
    - 审批确认后 `continueExecuteWithToolApproval` 仍调用 `directSendMessage()`：请求带 `toolApprovalList` 与全量
      messages（末尾为 `assistant(tool_calls)`）。
5. **运行中插话**：
    - `sendMessage()` 中运行中分支：`enqueueInterjectMessage()` 后立即调用 `POST ./interject`（加密信封，携带 `sessionId`
      与插话消息）；
      收到 `echo_interject` 回显后清理 `pendingInterjectEcho`；若后端返回非运行态则回退原有队列/普通发送逻辑；
    - 请求组装时 `req.interject` 字段兼容保留（可作为 pending 预置）。
6. **`directSendMessage` 精简**：
    - 移除“收到 toolCallsMap 后 `requestSessionContinue` 自动续跑”的分支（后端自动续跑）；保留审批弹窗流程；
    - 保留同一会话同一时刻一个 `/stream` 的单飞保护；
    - webjs 表单工具（radio/checkbox）拦截逻辑保留（请求前拦截最后一条 assistant 的 webjs 工具调用 → 弹表单 →
      写入 `webjsToolResults` 再发请求）。
7. **总结**：前端现有 `summarySessionHistory` / `requestAutoSummary` / `continueAfterSummaryHistory` 逻辑保留；
    - 后端按普通对话返回摘要 assistant 内容（不发 `action_summary_done`）；前端 `action==='summary-history'` 时归档旧消息并保留摘要；
      `needContinue` 时追加 `continue` 用户消息发起下一轮 `/stream`。
8. **TTS**：现有 `./tts/qwen/generate`、`./tts/server/speak` 相对路径在 `/ops/agent/` 下命中新控制器。
9. **工具标签/模型列表/上传下载/异步任务**：路径不变（`./tool/tags`、`./models`、`./tmp-file/...`、`./async/task/query`）。

---

## 8. 实施步骤

1. ✅ 文档落盘：`plan.md`、`todo.md`、`feature.md`（已按“每请求临时实例”修订）。
2. 核对基座/openai/ops 关键类签名（消息类、DTO、ToolManager、工具类、OpsSecureTransfer、前端关键 JS）。
3. 后端基础：`AgentOperateDto`、`AgentEventTypes`、`AgentModelFactory`、`AgentContextMapper`、`AgentApprovalStrategy`。
4. 后端转换与适配：`AgentMessageConverter`、`SseSecureWriter`、`AgentEventBridge`、`AgentToolContextAdapter`、
   `AgentToolManagerWrapper`、`AgentPromptInjector`、`AgentJsonUtil`。
5. 后端编排与控制器：`AgentActiveRun`、`AgentActiveRunRegistry`、`AgentChatService`、
   `AgentOpsController`、`AgentTtsOpsController`。
6. 前端：复制资源并改造（存储 key、路径、事件协议多轮、审批、总结、插话）。
7. 编译验证：Maven 编译（JDK8），确认未修改基座源码。
8. 逻辑核对与测试：转换器/事件映射/审批策略的测试或最小验证；逐项对照 `todo.md` 验收清单。
9. 记录与更新：随实现更新 `todo.md` 进度与 `feature.md` 落地情况。

---

## 9. 测试与验收计划

- 编译：`mvn -pl i2f-springboot/i2f-springboot-ops-starter compile -DskipTests`（必要时 `-am`）。
- 核心逻辑测试（新增测试类，若模块具备测试依赖）：
    - 消息双向转换（user/assistant/tool/system/附件）；
    - chunk → OpenAI delta 转换（text/thinking/tool_calls/usage）；
    - 工具定义 → `OpenAiToolDefinitionDto`；
    - 事件映射表覆盖（每个事件类型）；
    - sessionId 校验、审批策略、ActiveRun 注册/注销。
- 人工验收项（见 `todo.md` 验收清单）：
    - 加密开关开/关；
    - 模型列表、工具标签、临时文件上传/下载/预览；
    - 普通对话流式打字机（content/thinking）；
    - 工具调用：自动授权自动续跑、需审批暂停与恢复、拒绝原因回传；
    - 多轮工具循环（同一 SSE 请求内多轮）展示顺序；
    - LRU 工具、回收映射回显；
    - 插话（运行中发送、安全边界投递、回显）；
    - 总结（手动/自动，needContinue 续跑）；
    - 异步任务查询、TTS、webjs 表单；
    - 断开连接/取消后状态正确。

---

## 10. 风险与注意事项

- **基座改动边界**：既有能力缺口仍在适配层绕过并在 `feature.md`
  记录原生改造方案；本轮按需求对基座做了运行期上下文收敛（新增 `runtime` 包、移除 `HitlModelFactory/modelFactory`、
  Session/Agent 两级 `runtimeContext`）。
- **线程池泄漏风险**：基座 `HitlAgent` 默认 `toolPool` 已指向进程级共享 `HitlAgent.SHARED_TOOL_POOL`（不再每请求新建，
  `AgentChatService` 也不再自建工具线程池）；临时实例只保留自有驱动线程池 `driverPool`（Spring 销毁时关闭），
  `embeddingCache` 保持 null 使用基座共享单例；若未来新增共享线程池，仍需统一生命周期管理。
- **旧工具对 `ToolCallContextHolder` 的隐性依赖**：实现前逐类检索键使用，驱动前注入、finally 清理，避免线程复用污染或 NPE。
- **多轮流式的前端复杂度**：明确“轮次定稿（`assistant_done`）/新建占位”的时序，避免重复或丢失消息；`[DONE]` 仅作收尾。
- **临时 ActiveRun 并发安全**：注册/注销用 `ConcurrentHashMap` + 同一实例校验；`/interject` 仅运行中受理；`/stream` 同
  sessionId 单飞拒绝。
- **资源释放**：SSE `complete()`/`completeWithError()`；`restTemplate` 读取流 try-with-resources；临时文件句柄
  try-with-resources；线程中断状态复位。
- **安全**：
    - 所有输入（sessionId、fileUrl、md5、baseUrl）做格式校验与 SSRF/路径穿越防护（fileUrl 仅允许临时文件库内路径）；
    - 不允许明文记录 apiKey / cert；不落日志敏感信息；上传文件大小限制、文本解析大小限制。
- **旧协议兼容**：`/tmp-file/upload` 的 MD5 校验为旧前端协议兼容（与规范“不使用 MD5/SHA1”冲突），实现中仅用于兼容校验并在注释/feature
  说明。
- **规范**：单文件 ≤1000 行、单函数 ≤100 行、花括号、卫语句、魔法值常量化、关键逻辑注释。
