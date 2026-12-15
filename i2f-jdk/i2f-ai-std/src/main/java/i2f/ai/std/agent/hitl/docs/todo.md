# HitlAgent 通用 Agent 底座 —— 实施待办清单（todo）

> 关联方案：[plan.md](./plan.md)（v2，已确认决策 D1~D10）；框架设计见 [framework.md](./framework.md)
> ，上手示例见 [quickstart.md](./quickstart.md)。
> 状态图例：`[ ]` 待办 / `[~]` 进行中 / `[x]` 已完成 / `[-]` 本轮不做（记录备查）
> **当前进度**：阶段 A~E 编码、编译与真实模型回归（`chat` / `structure` / `persist` / `stream`）均已完成；单元测试按 D10
> 暂缓待补。

---

## 阶段 A：数据面与事件地基（plan §3、§4）

### A1. 事件模型

- [x] 新增 `event/HitlAgentEvent.java`：`type` / `data` / `seq` / `timestamp`，`@Data @NoArgsConstructor`，实现
  `BaseMutator<HitlAgentEvent>`
- [x] 新增 `event/HitlAgentEventType.java`：常量按 D3 组织
  - [x] ops
    同值保留：`ECHO_PROGRESS`、`ECHO_SYSTEM_INJECT`、`ECHO_SKILL`、`ECHO_DYNAMIC_TOOL`、`ECHO_LRU_TOOLS`、`DEFINITION_TOOL`、`REQUEST_TOOL`、`ECHO_TOOL`、`TOOL`、`ASSISTANT`、`ECHO_INTERJECT`、`ECHO_RECYCLE_MAP`、`ECHO_REQUEST_PAYLOAD`、`ECHO_USAGE`
    （预留）
    - [x] 基座新增：`ECHO_ERROR`、`ACTION_RUN_STATUS`、`ACTION_APPROVAL_REQUIRED`、`ACTION_SUMMARY_DONE`
- [x] 新增 `internal/HitlEventEmitter.java`：构造事件、填充 `timestamp` 并调用 `session.fireEvent`；`eventSeq` 自增（从 1
  起）、同步同线程分发、单消费者异常捕获隔离由 `HitlAgentSession.fireEvent` 实现
- [x] 依赖边界核对：`i2f-ai-std` 未引入 `i2f-springboot-ops-starter`；`hitl` 包所有 import
  仅 `java.*` / `javax.*` / `i2f.*` / `lombok.*`，`i2f-ai-std/pom.xml` 未改动

### A2. 数据面（HitlAgentSession）

- [x] 新增字段：`sessionId`、`historyList`、`errorMessage`、`pendingMessageList`、`pendingMessageActionMap`
  （transient，`IdentityHashMap`）、`toolCallCountMap`、`toolFailureCountMap`、`activeAction`、`running`
  （transient）、`eventSeq`、`mutex`（transient）、`eventConsumers`（transient）
- [x] 从 `HitlAgentContext`
  迁入字段：`currentInferCount`、`currentToolCallCount`、`lruToolNames`、`recycleMap`、`toolCallApprovalList`、`toolPreCalledResultList`、`structureResultTool`、`structureResult`
- [x] 新增事件便捷方法：`onEvent(Consumer)`（返回 session
  支持链式）、`offEvent(Consumer)`、`fireEvent(HitlAgentEvent)`、`pendingMessages()`、`historyMessages()`、`historyList()`
- [x] 新增/完善运行时懒初始化：`ensureRuntime(session)`（补齐 List/Map；`recycleMap` 重建为 `ConcurrentHashMap` 并过滤 null
  key/value；`eventConsumers` 懒建 `CopyOnWriteArrayList`；`mutex` 懒建）
- [x] 新增 `RunStatus.running = "running"`；保留原有 6 个状态常量
- [x] Lombok `@EqualsAndHashCode.Exclude @ToString.Exclude`
  标注 `mutex` / `eventConsumers` / `running` / `pendingMessageActionMap`
- [x] 非 transient 状态全部保持 POJO / List / Map 通用结构（满足持久化）
- [x] `sessionId`（`createSession` 生成 32 位小写无连字符 UUID）与 `historyList`（历史归档）已补充

### A3. 控制面收敛（HitlAgentContext）

- [x] 移除已迁入数据面的运行时状态字段及其默认初始化
- [x] `enableAlignToolCallResultOrder` 默认值改为 `true`（收口 P0-4）
- [x] 
  新增配置字段：`enableEchoRequestPayload=false`、`maxSingleToolCallCount=20`、`maxSingleToolSameArgumentFailureCount=3`、`extraToolList=null`
- [x] 保留所有配置型字段（工具/审批/回收/LRU/技能/RAG/历史/限额/结构化/system 合并/custom）

### A4. 请求与常量扩展

- [x] `HitlRequest` 新增 `action` 字段与常量接口 `HitlRequest.Action { String summary = "summary"; }`
- [x] `HitlAgent` 中常量 `HOLDER_KEY_RESP` 调整为 `HOLDER_KEY_SESSION`（`ToolCallContextHolder` 类本身不改）

---

## 阶段 B：会话驱动（统一追加模式，plan §5）

### B1. 对外 API（HitlAgent）

- [x] `createSession(HitlRequest request, HitlAgentContext ctx)`：初始化数据面（含 `ensureRuntime`），`prepare` 已移除并补
  Javadoc
- [x] `append(HitlAgentSession session, HitlRequest append)`：归一化消息入 `pendingMessageList`；空闲同步驱动 /
  运行中只入队；暂停态（`approval` / `summary_done`）只入队；补 Javadoc
- [x] `appendMessage(HitlAgentSession session, HitlMessage message)`：单条便捷追加
- [x] `resume(HitlAgentSession session)`：等价 `append(session, null)`，补 Javadoc
- [x] `resolveApproval(HitlAgentSession session, List<HitlToolCallApproval> approvals)`
  ：仅复制 `id / reject / rejectReason` 回填审批表（空列表=全部批准）后自动 `resume`
- [x] `complete(HitlRequest request, HitlAgentContext ctx)`：`createSession + append` 一次性阻塞调用（AiService 迁移预埋）
- [x] 移除旧 `next` 方法；原 `generate` 下沉为内部 `drive(session)`，原 `infer` 下沉为内部 `inferRound(session)`
- [x] 为 `createSession/append/resume/resolveApproval/complete` 与各 `RunStatus` / 恢复契约补齐 Javadoc（收口
  P1-12、P1-13）

### B2. 单飞与驱动循环

- [x] `drive(session)`：`synchronized(mutex)` + `running` 标志，实现 plan §5.2 状态机伪代码
- [x] 无丢失唤醒：入队与 `running` 判定同锁内完成；驱动者判空退出前同锁内复查 `pendingMessageList`
- [x] 统一状态迁移：所有对外状态变更集中 `updateRunStatus`（置 `runStatus` → 发射 `action_run_status`）
- [x] 驱动外层 `catch (Throwable)`：同锁内写入 `errorMessage`、清空 `activeAction`、置 `error`、复位 `running`
  ，再发射 `echo_error` + `action_run_status(error)`
- [x] `finally` 中复位 `running=false`（锁内）
- [x] 保留线程中断检查与 `interrupted` 状态；`finish` 后若队列非空继续循环
- [x] `runGenerateLoop(session)`：中断/推理上限/工具上限/总结命中/审批命中/结构化续跑/完成分支全部读写 session 数据面

### B3. 队列消费与安全边界

- [x] `isInterjectSafeBoundary(messageList)`：跳过非标准类型取最后一条 std 消息；`assistant` 且 `toolCallRequestList`
  非空 → 不安全；其余安全
- [x] `drainPendingMessages(session, targetList)`：空队列直接返回；总结独占轮跳过；非安全边界跳过；安全边界 FIFO 一次取完全部
- [x] 每条投递消息：**先发射 `echo_interject`**（data=原始消息），再写入 `session.messageList` 与 `targetList`（非 null 时）
- [x] 携带 action 的追加消息写入 `session.activeAction`；暂停态（approval / summary_done）保留 `activeAction`，finish /
  limited / interrupted / error / 未知状态时由 `drive` 清空
- [x] 消费时机一：`inferRound` 轮首 `drainPendingMessages(session, null)`（早于消息转换、技能/工具/RAG 推荐）
- [x] 消费时机二：工具执行结果回填后、`recycleToolMessage` 之后、`mergeTopSystemMessage`
  /模型调用之前调用 `drainPendingMessages(session, modelReq)`
- [x] 总结轮独占判定：消息列表含 `summary` 类型消息 **或** `activeAction == summary` 时不投递

### B4. 审批/总结/结构化恢复

- [x] 审批暂停出口：`toolCallApprovalList` 预置全量条目（需审批 `reject=true`、无需审批 `reject=false`
  ），发射 `action_approval_required`（`toolCalls` + `approvals`）+ `action_run_status(approval)`
- [x] 总结完成出口：发射 `action_summary_done`（data=总结 assistant 消息）+ `action_run_status(summary_done)`
- [x] `resolvedSummaryResult` 在模型产出总结 assistant 消息后完成历史重组并触发 `summary_done` 暂停；外部 `resume`
  基于已重组历史继续下一轮推理
- [x] 结构化输出内部续跑（`handleStructureResult`），最终从 `session.structureResult()` 取值
- [x] `inferRound` 末尾保持清空 `toolCallApprovalList` / `toolPreCalledResultList`（只活一轮契约）

---

## 阶段 C：模块拆分与事件埋点（plan §2.2、§5.5、§6）

### C1. 模块拆分（单文件 ≤1000 行、单方法 ≤100 行）

- [x] 抽离 `internal/HitlToolCallExecutor.java`：工具调用执行全流程（幂等跳过、审批判定、预执行、结构化临时工具、并行池、超时占位、顺序对齐、单工具限额/失败熔断、工具事件发射）
- [x] 抽离 `internal/HitlContextInjector.java`：技能推荐/清单注入、工具合并/过滤/LRU、主动 RAG
  注入及对应系统消息事件（结构化临时工具由 `HitlAgent.inferRound` 负责追加）
- [x] 抽离 `internal/HitlHistoryCompactor.java`
  ：历史截断/总结装配、`resolvedSummaryResult`、`recycleToolMessage`、`trimHeadUnpairedToolCalls`、`mergeTopSystemMessage`
- [x] `HitlEventEmitter` 集中事件构造与发射，协作类通过 `HitlAgent` 引用编排
- [x] 核对 `HitlAgent.java` 总行数 ≤1000，各方法体 ≤100 行（`truncateOrCompressMessageList` 已拆分辅助方法）

### C2. 事件埋点（按 plan §6 顺序）

- [x] `echo_progress`：准备上下文 / 工具调用中 / 模型推理中 / 推理完成
- [x] `echo_skill`：技能清单 system 临时消息注入时（不写历史）
- [x] `echo_system_inject`：技能推荐命中与主动 RAG 注入（前置 `SystemMessage`）时（不写历史）
- [x] `echo_dynamic_tool`：LRU 动态工具 `SYSTEM_PROMPT` 注入时
- [x] `echo_lru_tools`：LRU 裁剪完成后发射最终暴露的工具名列表（LRU 开关开启时）
- [x] `definition_tool`：本轮暴露工具定义逐个发射
- [x] `echo_request_payload`：`ctx.enableEchoRequestPayload=true` 时模型调用前（data=`AiRequest`）
- [x] `assistant`：assistant 消息写入 `messageList` 后
- [x] `request_tool`：assistant 携带 `tool_calls` 时逐个发射
- [x] `echo_tool` / `tool`：工具结果按最终回填顺序逐个发射（含拒绝/超时/异常/限额占位）；并行执行阶段不在工作线程发射
- [x] `echo_recycle_map`：历史回收后 `recycleMap` 非空或发生变化时（data=`Map<String,String>`）
- [x] `echo_interject`：见 B3（先于历史写入）
- [x] `echo_error`：驱动/推理异常
- [x] `action_run_status`：所有对外状态迁移点
- [x] `action_approval_required` / `action_summary_done`：对应暂停出口
- [x] `echo_usage` 仅保留常量，本轮不发射（`AiModel`/`AssistantMessage` 无 usage 字段）
- [x] 事件发射顺序核对：同轮内 `echo_progress(准备上下文...)` → `echo_interject` →
  注入/定义事件 → `echo_request_payload` → `assistant`/`request_tool`；下一轮工具回填 `echo_tool`/`tool`；状态事件在退出点

### C3. 额外工具合并（AiService 预埋）

- [x] `filterTools` 前合并 `toolManager.listTools()` 与 `ctx.extraToolList`，同名以 extra 覆盖
- [x] 合并结果参与 LRU/固定工具识别/`definition_tool` 发射/`session.toolList` 快照

### C4. 单工具限额与同参数失败熔断（plan §5.5）

- [x] 执行前检查 `toolFailureCountMap["name##arguments"]`，`maxSingleToolSameArgumentFailureCount > 0` 且达限时返回占位错误文本
- [x] `maxSingleToolCallCount > 0` 时执行前递增 `toolCallCountMap[name]`，超限返回占位错误文本（`<=0` 不限制）
- [x] 执行异常时 `toolFailureCountMap["name##arguments"]` +1；审批拒绝直接返回拒绝占位且不累计失败次数；结构化调用不参与限额与熔断
- [x] 占位结果同样生成 `ToolMessage` 保证配对，并走正常事件发射/顺序回填

---

## 阶段 D：缺陷收口清单（plan §1）

- [x] P0-4：`enableAlignToolCallResultOrder` 默认 `true`；工具事件按最终消息顺序发射
- [x] P0-5：事件系统落地（阶段 A/C）
- [x] P0-6：`HitlAgentSession` 升级为单 Session 数据面 + 待投递队列 + 单飞锁
- [x] P1-9：`trimHeadUnpairedToolCalls` 修正删除边界（含 `trimHeadEnd`）；遇非标准消息停止推进
- [x] P1-11：主动 RAG 仅在最后一条标准消息为 user 时检索；结果改为前置 `SystemMessage` 并发射 `echo_system_inject`
- [x] P1-12：文档明确 `inferRound` 不承担审批门；对外统一 `append/resume` 驱动
- [x] P1-13：恢复契约 Javadoc 化；驱动异常落入 `RunStatus.error` + `errorMessage`
- [x] P1-14：`recommendSkills` 判空 `ragWorker` / `model`
- [x] P2-1：LRU 裁剪与固定工具识别使用 `LinkedHashSet` 去重 + 固定工具后缀常量判断
- [x] P2-2：统一状态机，仅在对外状态迁移点设置并发射事件
- [x] P2-3：`RagEmbeddingCache` 改为可注入；默认懒创建共享单例（仅加载本地缓存，不启动后台刷盘线程）
- [x] 附加修复：`HitlHistoryCompactor.truncateHistory` 替换消息回插循环 off-by-one（`i > 0` → `i >= 0`）

---

## 阶段 E：Demo、测试工程与回归验证（plan §10、§12、§13）

- [x] `test/TestAgent.java.demo` 迁移到新 API：`createSession` + `append` / `appendMessage` + `onEvent`
  控制台回显 + `resolveApproval` / `resume`
- [x] Demo 覆盖手工验证路径：基础对话、审批拒绝/恢复、总结暂停/恢复、结构化输出
- [x] 单模块编译校验通过：`mvn -o -pl i2f-jdk/i2f-ai-std -am -DskipTests compile`（JDK 8，Reactor 33 模块 BUILD SUCCESS）
- [x] 新增独立测试工程 `i2f-tools/i2f-tools-hitl-test`：不纳入 `i2f-tools` 默认
  modules，通过 `<classifier>fat</classifier>` 依赖本地 install
  模块；含 `TestAgent` / `DateVo` / `HitlSmokeTest` / `HitlTestLog`，详见其 `readme.md`
- [x] 真实模型冒烟验证通过：`chat`（多轮对话 + `get_current_datetime` 自动工具调用 + 事件序列与 finish 状态）、`structure`
  （DateVo 结构化返回成功）
- [x] 边界修复：`complete` 无有效消息不触发推理并保留 `action`
  ；审批拒绝不计入同参数失败熔断；工具任务内部异常生成错误占位；`drive` 异常出口状态迁移与 `running`
  复位同锁完成；单轮审批表/预执行表 `clear()` 清空
- [x] 历史归档：`HitlAgentSession.historyList` 及 `historyMessages()`/`historyList()`；`AiMessage.copy()`
  与 `ToolCallRequest.copy()` 深拷贝下沉；`HitlHistoryCompactor`
  仅归档被丢弃消息（按对象身份去重），保证 `historyList + messageList` 为完整历史
- [x] 会话持久化：`HitlAgentSession.sessionId` + `newSessionId()`；`HitlAgentSessionStore`
  接口与 `DefaultHitlAgentSessionStore`
  文件系统实现（默认路径 `StdConst.RUNTIME_PERSIST_DIR/agent-sessions/{sessionId}/data.json`，UTF-8 JSON，`sessionId`
  白名单校验，写前建目录，缺失/空文件 `load` 返回 `null`）
- [x] 正式化调整：`HitlAgentResponse` 重命名为 `HitlAgentSession`；`DefaultHitlAgentSessionStore` 使用 Lombok `@Getter`
  ；模块文档统一迁至 `docs/`，并移除 `hitl/` 根目录重复旧文档
- [x] 固定 sessionId 持久化回归：测试工程 `HitlSmokeTest` 新增 `persist` 模式（`sessionId=fixed-session-structure-001`
  ，DateVo 结构化完成后保存→加载→状态等价校验→续跑「回复：收到」→再次保存/加载）；`persist` / `chat` / `structure` 三个模式退出码
  0，`persist regression PASS`，日志无明文密钥（详见 plan §13.4）
- [x] 逐条核对 plan §12 验收检查项并勾选；回写 plan/todo 进度
- [x] 流式打字机测试与文档同步：`HitlModelInvoker` 探测 `StreamAiModel` 并逐分片发射 `echo_assistant_delta`
  ；独立测试工程新增 `StreamStepPrinter`（`step` / `currStep` 初始 `start`，含 `thinking` → `think`，含 `text` →
  `content`，步骤变化时输出 `============` + `currStep ...` 分割行）与 `HitlSmokeTest` 的 `stream` 模式
  （`TestAgent.createAgent(boolean)` 可切换 `HttpOpenAiStreamAiModel`）；真实模型回归 `runStatus=finish`、
  `deltaCount=40`、`stepHistory=[think, content]`、最终 assistant 文本与 delta 累加一致；同步更新 `docs/`
  （plan/framework/quickstart/todo）与测试工程 `readme.md`

---

## 暂缓项：单元测试（按 D10，编码收尾后执行）

单元测试清单见 [plan.md](./plan.md) §11（无网络依赖，使用假 `AiModel` + 假 `ToolManager`）：

- [ ] 按 plan §11 第 1~13 项补齐单元测试并接入构建

---

## 本轮明确不做（记录备查）

- [-] ops 适配层（`i2f-springboot-ops-starter`）：事件 → SSE / `ECHO_*` 翻译、`HitlOpenAiAdapter`、前端协议兼容、双轨灰度
- [-] `AiServiceDynamicProxyHandler` 按新基座重写迁移（本轮仅基座预埋 `complete` / `extraToolList` / 结构化返回）
- [x] 流式输出（打字机 / `StreamAiModel` 探测）：后续已实现，`HitlModelInvoker` 探测 `StreamAiModel`
  流式回调并逐分片发射 `echo_assistant_delta`（data = `AssistantMessageChunk`），流结束后合并为完整 `AssistantMessage`
- [-] 多模态输入与工具多模态/特殊返回类型扩展点
- [-] 工具异步任务扩展点
- [-] 前端维持 / 后端维持双通道适配（基座已提供 `HitlAgentSessionStore` 抽象与 `DefaultHitlAgentSessionStore` 文件持久化）
- [-] 标签过滤链、工具拦截器、中断开关（D8 明确不做）
