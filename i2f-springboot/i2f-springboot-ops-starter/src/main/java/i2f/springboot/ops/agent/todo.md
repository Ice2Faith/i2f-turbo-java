# Agent 模块待办与进度（todo）

> 状态图例：`[ ]` 待办 ｜ `[~]` 进行中 ｜ `[x]` 已完成 ｜ `[!]` 阻塞/需确认
> 规范：进度尽早落盘，每完成一个阶段及时更新本文件。
> 相关文档：`plan.md`（实施计划）、`feature.md`（基座改造方式 + openai 包复用改造方式）。

---

## 0. 当前进度快照

- 当前阶段：**前端改造完成，待集成回归与验收**
- 最近更新时间：已完成任务 2.1~2.6 与第 3 节前端复制与协议改造（模块离线编译通过），下一步进行回归与验收测试。
- 已完成：
    -
    基座调研：`HitlAgent` / `HitlAgentSession` / `HitlAgentContext` / `HitlRequest` / `HitlMessage` / `HitlAgentEventType` /
    `HitlModelInvoker` / `HitlToolCallExecutor` / `HitlContextInjector` / `HitlHistoryCompactor` / 审批策略 /
    `HttpOpenAiStreamAiModel` / `HttpOpenAiModelStreamApi` / `OpenAiMessageHelper`。
    - 旧实现调研：`OpenAiOpsController`（1813 行）、`assets/ops/open-ai/index.html`、`js/*.js`、openai 包 DTO/工具/异步任务/TTS
      清单。
    - 完成文档落盘：`plan.md`、`feature.md`（B-01~B-20、O-01~O-13）、`todo.md`；已按“每请求临时构建 HitlAgent + 临时 ActiveRun
      注册表”修订。
    - 后端全部实现：`data/*`、`service/*`
      （AgentChatService/AgentActiveRun/Registry/ModelFactory/ContextMapper/ApprovalStrategy）、
      `support/*`（MessageConverter/EventBridge/SseSecureWriter/ToolContextAdapter/ToolManagerWrapper/PromptInjector）、
      `util/AgentJsonUtil`、`controller/AgentOpsController`、`controller/AgentTtsOpsController`；
      模块离线编译（`-am compile -o -q`）通过。
    - 前端复制与协议改造：`resources/assets/ops/agent/**` 已从 `open-ai`
      复制并完成加密/明文兼容、多轮占位、审批回填、`/interject`、`/cancel`、SHA-256 上传、存储 key 与路径替换。
- 未完成：回归与验收测试。
- 架构要点（已确定）：
    - 每 `/stream` 请求新建 `HitlAgent` + `HttpOpenAiStreamAiModel`
      （共享 `toolPool`/`embeddingCache`/`toolManager`/`ragWorker`/`skillsTools`）；
    - 无跨请求服务端会话状态，全量 messages 重建；审批回填走 `resolveApproval`；总结轮按普通对话；
    - 仅请求驱动期间在 `AgentActiveRunRegistry` 登记临时 ActiveRun（支持 `/interject`、`/cancel`），finally 注销。

---

## 1. 文档产物

- [x] `plan.md`：架构、模块划分、端点设计、请求驱动模型、事件映射表、配置映射、前端改造清单、测试与风险
- [x] `todo.md`：本文件（待办与进度）
- [x] `feature.md`：重点记录基座改造方式与 openai 包复用改造方式（B-01~B-20、O-01~O-13、替代路线、回归清单）

---

## 2. 后端实现任务（i2f.springboot.ops.agent）

### 2.1 基础数据与配置

- [x] `data/AgentOperateDto.java`：继承 `OpenAiOperateDto`，扩展 `sessionId`、`summaryNeedContinue`、`autoApprovalToolTags`
- [x] `data/AgentEventTypes.java`
  ：补充扩展事件类型常量（`action_approval_required`、`action_summary_done`、`action_run_status`、`assistant_done`、`echo_error`、`[DONE]`
  等）
- [x] `service/AgentModelFactory.java`：按 `meta.baseUrl/apiKey + completion.model`
  构建 `HttpOpenAiStreamAiModel`/`HttpOpenAiModelStreamApi`（子类覆写 `stream()` 修正 `OpenAiMessageHelper` 第108行缺陷）
- [x] `service/AgentContextMapper.java`：DTO → `HitlAgentContext`（开关、限额、回收 10/512、LRU + 固定工具补偿、历史 50、审批策略）
- [x] `service/AgentApprovalStrategy.java`：对齐前端 `autoApprovalToolTags` / `enableFullAccess` 语义的审批策略

### 2.2 运行期临时上下文

- [x] `service/AgentActiveRun.java`
  ：单次请求运行上下文（临时 `HitlAgent`、`HitlAgentSession`、`driverThread`、`SseSecureWriter`
  、请求级扩展状态：`req`/`hasAttachFiles`/`toolFileMessages`/`asyncTaskMessages`/`sessionRecordsMap`/`recycleMap`/`HitlMessage<->OpenAiMessageVo`
  映射）
- [x] `service/AgentActiveRunRegistry.java`：`ConcurrentHashMap<String, AgentActiveRun>`、`sessionId`
  白名单校验、注册（同会话运行中拒绝）/注销（同一实例校验）/查询

### 2.3 转换与事件适配（核心）

- [x] `support/AgentMessageConverter.java`：
    - [x] 前端 `OpenAiMessageVo`/原始消息 JSON → `HitlMessage`
      （user/assistant/tool/system；reasoning_content、tool_calls、attachFiles）
    - [x] 多模态图片：`enableVisionImage` 时压缩 + base64 data-url 写入 `UserMessage.files`
      （复用 `ImageCompressor`、`OpenAiOpsProperties.vision`），`<upload_files>` 文本追加以旧逻辑为准
    - [x] `HitlMessage` / `AssistantMessageChunk` → OpenAI 兼容 chunk/消息结构（content/thinking/tool_calls/usage）
    - [x] `ToolDefinition` → `OpenAiToolDefinitionDto`（name/description/parameterNames/tags/bindClass/bindMethod）
    - [x] `ToolCallRequest` → OpenAI `tool_calls` / `RequestOpenAiToolMessage` / `EchoOpenAiToolMessage`
    - [x] `HitlMessage.assistant.usage` → `echo_usage`（`{prompt_tokens,completion_tokens,total_tokens}`）
- [x] `support/SseSecureWriter.java`：加密/明文 SSE 写出、`echoJsonMessage` 对齐、`[DONE]`、错误信封、客户端断开保护
- [x] `support/AgentEventBridge.java`：订阅 `HitlAgentEvent`，按映射表转换为旧前端协议事件（见 plan.md 第 4 节）
    - [x] `ECHO_PROGRESS`/`ECHO_SKILL`/`ECHO_DYNAMIC_TOOL`/`ECHO_SYSTEM_INJECT`/`DEFINITION_TOOL`
    - [x] `ECHO_ASSISTANT_DELTA`（转 OpenAI delta）与 `ASSISTANT`（`assistant_done` + usage 补发）
    - [x] `REQUEST_TOOL`/`ECHO_TOOL`/`TOOL`/`ECHO_INTERJECT`
    - [x] `ECHO_LRU_TOOLS`/`ECHO_RECYCLE_MAP`/`ECHO_REQUEST_PAYLOAD`/`ECHO_ERROR`
    - [x] `ACTION_APPROVAL_REQUIRED`/`ACTION_SUMMARY_DONE`/`ACTION_RUN_STATUS`

### 2.4 工具与提示适配

- [x] `support/AgentToolContextAdapter.java`：
    - [x] 核对 openai 工具对 `ToolCallContextHolder`
      的键依赖（SessionRecordTools/RecycleTools/LoopEngineeringTools/TruthStoreTools/WebjsTools/AgentTools/MemoryTools/TmpFileTools）
    - [x] 每次驱动前注入旧上下文（`HttpServletToolContextUtil.fillToolContext`、`req`、sessionRecordsMap、memoryBucket 等）
    - [x] 驱动后采集 sessionRecordsMap 变化并发送 `echo_session_records_map`；`enableTruth` 时发 `echo_truth_sync`
      ；finally 清理线程上下文
- [x] `support/AgentToolManagerWrapper.java`：
    - [x] 按请求开关过滤工具（对齐旧 `filterRequestTools`：Memories/Truth/Skills/Rags/LruTools；过滤旧 RecycleTools
      避免与基座冲突）
    - [x] 补充基座本地工具（`i2f.ai.std.agent.hitl.tools.RecycleTools`、`DynamicToolLoaderTools(delegate)`
      ），屏蔽旧回收工具与旧 `McpProviderTools`
    - [x] 
      固定工具集合补齐（TmpFileTools/SessionRecordTools/TruthStoreTools/MemoryTools/RecycleTools/LoopEngineeringTools/动态加载器）并供前置写入 `session.lruToolNames`
    - [x] 拦截工具特殊返回值 `FileAttachMessage` / `AsyncTaskMessage`
      ，收集附件/任务并回显 `echo_attach_files`/`echo_async_tasks`
    - [x] 工具异常统一格式由基座 `HitlToolCallExecutor` 处理（`call tool error! {class}: {msg}`）
- [x] `support/AgentPromptInjector.java`：
    - [x] Truth（`enableTruth` + `truthContent`）→ `# 关键事实` 注入 + `echo_truth_content`
    - [x] TruthStoreTools 提示 → `echo_truth_prompt`
    - [x] LoopEngineering → `echo_loop_engineering`
    - [x] AgentsPrompt（`enableAgentsMarkdown`）→ `echo_system_inject`
    - [x] SessionRecordTools system prompt → `echo_system_inject`
    - [x] 技能清单 → `echo_skill`；动态工具提示 → `echo_dynamic_tool`（由基座 `HitlContextInjector` 承担，条件差异已记录
      feature.md）
    - [x] 注入条件（最后为 user/system 或 30% 概率）与顺序对齐旧控制器

### 2.5 核心编排

- [x] `service/AgentChatService.java`：
    - [x] 入参解密与校验（必填字段、sessionId 格式、消息上限、单条长度上限）
    - [x] 每请求临时构建 `HitlAgent`（共享 pool/cache/toolManager/ragWorker/skillsTools）+ `HitlAgentContext`
    - [x] 全量消息转种子（`AgentMessageConverter`）+ 提示注入（`AgentPromptInjector`）
    - [x] 创建 session 并预置 recycleMap/lruToolNames/toolPreCalledResultList；注册 ActiveRun
    - [x] 驱动分支：`toolApprovalList` 非空 → `resolveApproval`；旧 `interject` 字段 → `append`；否则 `resume`
    - [x] 驱动放共享线程池执行；记录 driverThread；finally 注销 ActiveRun、清理上下文与中断状态
    - [x] 收尾回显（sessionRecordsMap/truthSync/attachFiles/asyncTasks）与 `[DONE]`，错误兜底
    - [x] `/interject`：查 ActiveRun → 转 `HitlMessage` → 在 `session.mutex()`
      锁内检查运行态后直接写入 `pendingMessageList` 只入队（避免二次驱动竞争）；非运行态返回提示
    - [x] `/cancel`：查 ActiveRun → `driverThread.interrupt()`
- [x] `util/AgentJsonUtil.java`：JSON 转换工具

### 2.6 控制器与复用端点

- [x] `controller/AgentOpsController.java`：
    - [x] `@RequestMapping(OpsConsts.SPEL_BASE_URL + "/agent")`、`@ConditionalOnExpression("${i2f.springboot.ops.agent.enable:false}")`、`@ConditionalOnClass(RestTemplate.class)`
      、实现 `IOpsProvider`
    - [x] `getMenus()`：菜单 title/subTitle/icon/href(`./agent/index.html`)/group(AI)
    - [x] `/` 转发 `index.html`
    - [x] `/models`（POST 解密 + GET {baseUrl}/models）
    - [x] `/tmp-file/upload`、`/tmp-file/download`、`/tmp-file/inline`（复用 `TmpFileTools`/`OfficeFormatUtil`/旧逻辑，含摘要校验与
      parsedText，try-with-resources 修复）
    - [x] `/tool/tags`
    - [x] `/async/task/query`（复用 `AsyncTaskDispatcher`）
    - [x] `/stream`（SSE 5 分钟，调用 `AgentChatService`）
    - [x] `/interject`、`/cancel`
- [x] `controller/AgentTtsOpsController.java`：`/tts/qwen/generate`、`/tts/server/speak` 复用 openai TTS 实现
- [x] 参数与安全校验（SSRF/路径穿越、上传大小/类型、上传摘要校验改为 SHA-256，req 字段名 `md5` 保留兼容；文件流
  try-with-resources）
- [x] 修正 `SseSecureWriter`：调用 `transfer.success/error` 前补 `OpsTimeCounter.begin()`
  ，避免共享驱动线程池上 `OpsTimeCounter.end()` NPE

---

## 3. 前端改造任务（resources/assets/ops/agent）

- [x] 复制 `assets/ops/open-ai/**` → `assets/ops/agent/**`（保留 `../lib/**` 离线依赖引用）
- [x] 存储 key：`ops:open-ai-chat:data` → `ops:agent-chat:data`（index.html + js/store-data-mixins.js）
- [x] 路径替换：`../open-ai` → `../agent`（全量 Grep 核对）
- [x] 请求字段：`req.sessionId`、`req.summaryNeedContinue`（兼容字段）、`req.autoApprovalToolTags`
- [x] `handleChunk` 多轮适配：
    - [x] `assistant` delta 累积 + `assistant_done` 定稿当前轮（tool_calls/usage）
    - [x] 多轮场景自动创建新的助手占位消息
    - [x] `request_tool` 事件展示（去重兼容 `[DONE]` 本地回放）
    - [x] `action_approval_required` → 构建 `form.toolApprovalList` 并弹审批框
    - [x] `action_run_status` 安全处理
    - [x] `[DONE]` 仅收尾，不再自动 `requestSessionContinue`
- [x] 运行中插话：
    - [x] `sendMessage()` 运行中分支：加密 POST `./interject`（携带 sessionId + 消息）；`pendingInterjectEcho` 回显清理；失败回退提示
    - [x] 兼容请求中 `interject` 字段（可选）
- [x] 审批确认流程：`continueExecuteWithToolApproval` → 普通 `/stream` 带 `toolApprovalList`（后端 `resolveApproval`）
- [x] 总结流程：现有 `summarySessionHistory`/`requestAutoSummary`/`continueAfterSummaryHistory`
  保持可用，`summaryNeedContinue` 正确传递
- [x] webjs 表单工具（radio/checkbox）拦截与 `webjsToolResults` 回传保留
- [x] 
  TTS/模型列表/标签/上传下载/异步任务端点路径核对（`./models`、`./tool/tags`、`./tmp-file/*`、`./async/task/query`、`./tts/*`）
- [x] 本地离线依赖与组件库未新增 CDN 引用

---

## 4. 编译与测试

- [x] 
  编译：`C:\home\maven\apache-maven-3.6.3\bin\mvn.cmd -pl i2f-springboot/i2f-springboot-ops-starter compile -DskipTests`
  （必要时加 `-am`）
- [x] 确认未修改基座：`git status` 检查 `i2f-ai-std`、`i2f-ai-rest-openai` 无改动
- [ ] 单测（如模块具备测试依赖）：
    - [ ] `AgentMessageConverter` 双向转换测试
    - [ ] `AgentEventBridge` 事件映射测试
    - [ ] 审批策略测试
    - [ ] `AgentActiveRunRegistry` 注册/注销测试

---

## 5. 验收清单（人工/集成）

- [ ] 菜单入口：Ops 首页出现 Agent 菜单，点击进入 `/ops/agent/`
- [ ] 加密开关（`encryptOutput=true`）与明文模式均可正常对话
- [ ] `/models` 加载模型列表、`/tool/tags` 加载标签
- [ ] 临时文件上传、下载、inline 预览（图片/Office/文本 parsedText）、md5 校验异常提示
- [ ] 普通对话：SSE 打字机（content、reasoning_content）、进度显示、usage 累计
- [ ] 工具调用：自动免审批工具自动执行并继续推理；需审批工具弹窗、批准执行、拒绝原因回传、后续推理正确
- [ ] 多轮工具循环（同一 SSE 请求内多次 tool_calls + 推理）消息展示顺序正确
- [ ] 工具结果回收（`echo_recycle_map`）、LRU 工具回显（`echo_lru_tools`）、请求载荷回显（`echo_request_payload`）
- [ ] 插话：运行中发送，安全边界被投递并收到 `echo_interject`，未回显时前端回退逻辑正确
- [ ] 会话总结：手动与自动触发、`needContinue` 继续对话、历史归档正确
- [ ] 异步任务工具结果展示与状态刷新（`/async/task/query`）
- [ ] webjs 表单工具（radio/checkbox）弹窗与结果回传
- [ ] TTS（千问生成、服务端播放）
- [ ] 中断/断开连接：取消后会话可继续新对话（无残留服务端状态）
- [ ] 并发多会话请求互相隔离（各自临时 HitlAgent 与模型）

---

## 6. 基座改造待办（不在本次实施范围，详见 feature.md）

- [ ] 每请求/每会话模型解析 SPI（ModelResolver）
- [ ] 共享 toolPool/embeddingCache 的 Builder/注入约定
- [ ] `ECHO_USAGE` 事件（含 usage-only 分片处理）
- [ ] 多模态图片加载/压缩编码 SPI
- [ ] 系统提示注入扩展点 SPI（Truth/Memory/LoopEngineering/AgentsMarkdown/自定义）
- [ ] 工具推荐策略 SPI（embedding + LLM 意图识别）与推荐事件
- [ ] 工具结果后处理钩子（附件/异步任务/特殊结果）
- [ ] 事件类型扩展与自定义事件发射公开化
- [ ] 会话扩展状态字段（extensions）
- [ ] 协作式取消/中断能力（session cancel token）
- [ ] 会话持久化存储接入与不可序列化字段处理
- [ ] 动态审批策略/标签透传
- [ ] 工具过滤（按绑定类/标签）扩展点
- [ ] 总结轮：自定义提示词/语言参数、needContinue 语义、摘要类型标记

---

## 7. 变更记录

- 文档阶段（2026-12-16）：创建 `plan.md`、`todo.md`、`feature.md`。
- 架构调整（2026-12-16）：采纳“每 `/stream` 请求临时构建 `HitlAgent` 实例”建议；撤销长期会话注册表/审批保留 holder/基座
  summary 机制方案，
  更新 `plan.md`、`feature.md`（B-01/B-11/B-12/B-13/B-14/B-18）、`todo.md`。
- 后端基础实现（2026-12-16）：完成任务 2.1，新增 `data/AgentOperateDto`、`data/AgentEventTypes`、
  `service/AgentModelFactory`、`service/AgentContextMapper`、`service/AgentApprovalStrategy`；
  核对并记录 `OpenAiMessageHelper` 第108行拼接缺陷、旧回收默认 10/512、旧固定工具/推荐差异到 `feature.md`。
- 转换与运行期上下文实现（2026-12-16）：完成任务 2.2~2.4，新增 `util/AgentJsonUtil`、`support/SseSecureWriter`、
  `support/AgentMessageConverter`、`support/AgentEventBridge`、`support/AgentToolContextAdapter`、`support/AgentToolManagerWrapper`、
  `support/AgentPromptInjector`、`service/AgentActiveRun`、`service/AgentActiveRunRegistry`；
  包装器补齐基座本地工具 `RecycleTools`/`DynamicToolLoaderTools` 并屏蔽旧回收工具与旧 `McpProviderTools`；
  修正 `AgentToolContextAdapter` 中 `AgentOperateDto` 包引用错误；模块离线编译（`-am compile -o`）通过。
  下一步：任务 2.5 核心编排与 2.6 控制器。
- 核心编排与控制器实现（2026-12-16）：完成任务 2.5~2.6，新增 `service/AgentChatService`、`controller/AgentOpsController`、
  `controller/AgentTtsOpsController`；每 `/stream` 请求临时构建 `HitlAgent` + `HttpOpenAiStreamAiModel`，请求结束丢弃，
  仅在驱动期间注册临时 `AgentActiveRun` 支持 `/interject` 与 `/cancel`；保留原始明文 JSON 以提取 `reasoning_content`；
  `SseSecureWriter` 补 `OpsTimeCounter.begin()`；`/tmp-file/upload` 摘要算法由 MD5 升级为 SHA-256（字段名 `md5` 兼容）；
  修正 `AgentChatService`/`AgentOpsController` 包引用错误后模块离线编译通过。下一步：第 3 节前端复制与协议改造。
- 前端复制与协议改造（2026-12-16）：完成第 3 节全部项：`assets/ops/agent/**` 前端替换存储 key 与 `../agent` 路径，上传摘要改
  SHA-256；
  请求增加 `sessionId`/`autoApprovalToolTags`/`summaryNeedContinue`，审批列表发送后清空；
  `handleChunk` 兼容加密/明文 `[DONE]`
  ，新增 `request_tool`/`assistant_done`/`action_approval_required`/`action_run_status`/`action_summary_done` 分支，
  采用多轮助手占位（定稿后新建尾部占位、结束时清理空占位），`echo_attach_files`/`echo_async_tasks` 归属最后定稿助手消息；
  运行中插话改走加密 `./interject` 并乐观登记待回显列表、失败回退本地队列；右键中断增加 `./cancel`；
  总结归档仅在非挂起/非中断时执行并归档最后定稿助手消息。模块离线编译（`-am compile -o -q`）与内联脚本语法检查通过。下一步：集成回归与验收测试。
