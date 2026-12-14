# HitlAgent 通用 Agent 底座 —— 实施待办清单（todo）

> 关联方案：[plan.md](./plan.md)（v2，已确认决策 D1~D10）
> 状态图例：`[ ]` 待办 / `[~]` 进行中 / `[x]` 已完成 / `[-]` 本轮不做（记录备查）
> 节奏说明：按 D10，单元测试暂缓，先完成编码与单模块 `compile` 校验；每完成一个阶段及时回写本清单与 [plan.md](./plan.md) 状态。
> **当前进度**：阶段 A~E 编码与编译校验已完成（JDK 8 下 `i2f-ai-std` BUILD SUCCESS）；单元测试暂缓待补。

---

## 阶段 A：数据面与事件地基（plan §2、§3、§4）

### A1. 事件模型

- [x] 新增 `event/HitlAgentEvent.java`：`type` / `data` / `seq` / `timestamp`，`@Data @NoArgsConstructor`
  ，实现 `BaseMutator<HitlAgentEvent>`（与现有 POJO 风格一致）
- [x] 新增 `event/HitlAgentEventType.java`：常量按 D3 组织
    - [x] ops
      同值保留：`ECHO_PROGRESS`、`ECHO_SYSTEM_INJECT`、`ECHO_SKILL`、`ECHO_DYNAMIC_TOOL`、`ECHO_LRU_TOOLS`、`DEFINITION_TOOL`、`REQUEST_TOOL`、`ECHO_TOOL`、`TOOL`、`ASSISTANT`、`ECHO_INTERJECT`、`ECHO_RECYCLE_MAP`、`ECHO_REQUEST_PAYLOAD`、`ECHO_USAGE`
      （预留）
    - [x] 基座新增：`ECHO_ERROR`、`ACTION_RUN_STATUS`、`ACTION_APPROVAL_REQUIRED`、`ACTION_SUMMARY_DONE`
- [x] 新增 `internal/HitlEventEmitter.java`：构造事件、填充 `timestamp` 并调用 `session.fireEvent`；`eventSeq` 自增（从 1
  起）、同步同线程分发、单消费者异常捕获隔离由 `HitlAgentSession.fireEvent` 实现（不中断流程、不自动移除）
- [x] 确认 `i2f-ai-std` 不引入任何 `i2f-springboot-ops-starter` 依赖
- [x] 依赖边界核对：`i2f-jdk/*` 仅依赖 JDK 与 jdk 模块内既有模块，不引入三方依赖；`hitl` 包所有 import
  仅 `java.*` / `javax.*` / `i2f.*` / `lombok.*`，`i2f-ai-std/pom.xml` 未新增依赖

### A2. 数据面（HitlAgentSession）

- [x] 新增字段：`errorMessage`、`pendingMessageList`、`pendingMessageActionMap`
  （transient，`IdentityHashMap`）、`toolCallCountMap`、`toolFailureCountMap`、`activeAction`、`running`
  （transient）、`eventSeq`、`mutex`（transient）、`eventConsumers`（transient）
- [x] 从 `HitlAgentContext`
  迁入字段：`currentInferCount`、`currentToolCallCount`、`lruToolNames`、`recycleMap`、`toolCallApprovalList`、`toolPreCalledResultList`、`structureResultTool`、`structureResult`
- [x] 新增事件便捷方法：`onEvent(Consumer)`（返回 session
  支持链式）、`offEvent(Consumer)`、`fireEvent(HitlAgentEvent)`、`pendingMessages()`
- [x] 新增/完善运行时懒初始化：`ensureRuntime(session)`（补齐 List/Map；`recycleMap` 重建为 `ConcurrentHashMap` 并过滤 null
  key/value；`eventConsumers` 懒建 `CopyOnWriteArrayList`；`mutex` 懒建）
- [x] 新增 `RunStatus.running = "running"`；保留原有 6 个状态常量
- [x] Lombok `@EqualsAndHashCode.Exclude @ToString.Exclude` 标注 `mutex` / `eventConsumers`
- [x] 非 transient 状态全部保持 POJO / List / Map 通用结构（满足 D9 持久化预留）
- [x] 后续补充：`sessionId`（`createSession` 生成 32 位小写无连字符 UUID）、`historyList`（历史归档，见阶段 E 记录）

### A3. 控制面收敛（HitlAgentContext）

- [x] 移除已迁入数据面的运行时状态字段及其默认初始化
- [x] `enableAlignToolCallResultOrder` 默认值改为 `true`（收口 P0-4）
- [x] 
  新增配置字段：`enableEchoRequestPayload=false`、`maxSingleToolCallCount=20`、`maxSingleToolSameArgumentFailureCount=3`、`extraToolList=null`
- [x] 保留所有配置型字段（工具/审批/回收/LRU/技能/RAG/历史/限额/结构化/system 合并/custom）

### A4. 请求与状态常量扩展

- [x] `HitlRequest` 新增 `action` 字段与常量接口 `HitlRequest.Action { String summary = "summary"; }`
- [x] `HitlAgent` 中常量 `HOLDER_KEY_RESP` 调整为 `HOLDER_KEY_SESSION`（替代原 `HOLDER_KEY_RESP`
  语义；`ToolCallContextHolder` 类本身不改）

---

## 阶段 B：会话驱动（统一追加模式，plan §5）

### B1. 对外 API（HitlAgent）

- [x] `createSession(HitlRequest request, HitlAgentContext ctx)`：初始化数据面（含 `ensureRuntime`），`prepare` 重命名并移除旧方法，补
  Javadoc
- [x] `append(HitlAgentSession session, HitlRequest append)`：归一化消息入 `pendingMessageList`；空闲同步驱动 /
  运行中只入队；暂停态（`approval` / `summary_done`）只入队；补 Javadoc
- [x] `appendMessage(HitlAgentSession session, HitlMessage message)`：单条便捷追加
- [x] `resume(HitlAgentSession session)`：等价 `append(session, null)`，补 Javadoc
- [x] `resolveApproval(HitlAgentSession session, List<HitlToolCallApproval> approvals)`：回填审批表（拒绝项 `reject=true`
  ，空列表=全部批准）后自动 `resume`
- [x] `complete(HitlRequest request, HitlAgentContext ctx)`：`createSession + append` 一次性阻塞调用（AiService 迁移预埋）
- [x] 移除旧 `next` 方法；原 `generate` 下沉为内部 `drive(session)`，原 `infer` 下沉为内部 `inferRound(...)`
- [x] 为 `createSession/append/resume/resolveApproval/complete` 与各 `RunStatus` / 恢复契约补齐 Javadoc（收口
  P1-12、P1-13）

### B2. 单飞与驱动循环

- [x] `drive(session)`：`synchronized(mutex)` + `running` 标志，实现 plan §5.2 状态机伪代码
- [x] 无丢失唤醒：入队与 `running` 判定同锁内完成；驱动者判空退出前同锁内复查 `pendingMessageList`
- [x] 统一状态迁移：所有对外状态变更集中 `setStatus`（置 `runStatus` → 发射 `action_run_status`）
- [x] 驱动外层 `catch (Throwable)`：写入 `errorMessage`，置 `error`，发射 `echo_error` + `action_run_status(error)`
- [x] `finally` 中复位 `running=false`（锁内）
- [x] 保留线程中断检查与 `interrupted` 状态；`finish` 后若队列非空继续循环
- [x] `runGenerateLoop(session)`：中断/推理上限/工具上限/总结命中/审批命中/结构化续跑/完成分支全部读写 session 数据面，去除两处
  null 瞬时 `runStatus` 重建（P2-2）

### B3. 队列消费与安全边界

- [x] `isInterjectSafeBoundary(messageList)`：跳过非标准类型取最后一条 std 消息；`assistant` 且 `toolCallRequestList`
  非空 → 不安全；其余安全
- [x] `drainPendingMessages(session, targetList)`：空队列直接返回；总结独占轮跳过；非安全边界跳过；安全边界 FIFO 一次取完全部
- [x] 每条投递消息：**先发射 `echo_interject`**（data=原始消息），再写入 `session.messageList` 与 `targetList`
- [x] 携带 action 的追加消息写入 `session.activeAction`；总结运行序列 `finish` 后清空 `activeAction`
- [x] 消费时机一：`inferRound` 轮首安全边界消费（早于技能/工具/RAG 推荐与消息转换）
- [x] 消费时机二：`callTools` 结果回填后、`recycleToolMessage` 之后、`mergeTopSystemMessage`/模型调用之前消费
- [x] 总结轮独占判定：消息列表含 `summary` 类型消息 **或** `activeAction == summary` 时不投递

### B4. 审批/总结/结构化恢复

- [x] 审批暂停出口：`toolCallApprovalList` 预置全量条目（需审批 `reject=true`、无需审批 `reject=false`
  ），发射 `action_approval_required`（`toolCalls` + `approvals`）+ `action_run_status(approval)`
- [x] 总结完成出口：发射 `action_summary_done`（data=总结 assistant 消息）+ `action_run_status(summary_done)`
- [x] `resolvedSummaryResult` 命中后经 `resume` 装配继续，直至 `finish`
- [x] 结构化输出内部续跑（`handleStructureResult`），最终从 `session.structureResult()` 取值
- [x] `inferRound` 末尾保持清空 `toolCallApprovalList` / `toolPreCalledResultList`（只活一轮契约）

---

## 阶段 C：模块拆分与事件埋点（plan §2.2、§5.5、§6）

### C1. 模块拆分（单文件 ≤1000 行、单方法 ≤100 行）

- [x] 抽离 `internal/HitlToolCallExecutor.java`：`callTools` 全流程（幂等跳过、审批判定、预执行、结构化临时工具、并行池、超时占位、顺序对齐、单工具限额/失败熔断、工具事件发射）
- [x] 抽离 `internal/HitlContextInjector.java`：技能推荐/清单注入、工具合并/过滤/LRU、主动 RAG 注入、结构化工具注入及对应系统消息事件
- [x] 抽离 `internal/HitlHistoryCompactor.java`
  ：历史截断/总结装配、`resolvedSummaryResult`、`recycleToolMessage`、`trimHeadUnpairedToolCalls`、`mergeTopSystemMessage`
- [x] `HitlEventEmitter.getInstance()` 或通过 `HitlAgent` 注入协作类，保持 `@Data` 链式赋值风格不被破坏
- [x] 核对 `HitlAgent.java` 总行数 ≤1000，各方法体 ≤100 行（核对后 HitlAgent 958 行；`truncateOrCompressMessageList`
  已拆分辅助方法）

### C2. 事件埋点（按 plan §6 顺序）

- [x] `echo_progress`：准备上下文 / 工具调用中 / 模型推理中 / 推理完成
- [x] `echo_skill`：技能清单 system 临时消息注入时（不写历史）
- [x] `echo_system_inject`：技能推荐命中（`add(0, ...)`）与主动 RAG 注入（前置 `SystemMessage`）时（不写历史）
- [x] `echo_dynamic_tool`：LRU 动态工具 `SYSTEM_PROMPT` 注入时
- [x] `echo_lru_tools`：LRU 裁剪完成后（LRU 开关开启时）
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
- [x] 事件发射顺序核对：同轮内 `echo_interject` → `echo_request_payload` → `assistant`/`request_tool`
  ；下一轮工具回填 `echo_tool`/`tool`；状态事件在退出点

### C3. 额外工具合并（AiService 预埋）

- [x] `filterTools` 阶段合并 `toolManager.listTools()` 与 `ctx.extraToolList`，同名以 extra 覆盖
- [x] 合并结果参与 LRU/固定工具识别/`definition_tool` 发射/`session.toolList` 快照

### C4. 单工具限额与同参数失败熔断（plan §5.5）

- [x] 执行前检查 `toolFailureCountMap["name##arguments"]` 是否达 `maxSingleToolSameArgumentFailureCount`，达限返回占位错误文本
- [x] 执行前递增 `toolCallCountMap[name]`，超 `maxSingleToolCallCount` 返回占位错误文本
- [x] 执行异常时 `toolFailureCountMap["name##arguments"]` +1
- [x] `<=0` 时不限制；占位结果同样生成 `ToolMessage` 保证配对，并走正常事件发射/顺序回填

---

## 阶段 D：缺陷收口清单（plan §1.3）

- [x] P0-4：`enableAlignToolCallResultOrder` 默认 `true`；工具事件按最终消息顺序发射
- [x] P0-5：事件系统落地（阶段 A/C）
- [x] P0-6：`HitlAgentSession` 升级为单 Session 数据面 + 待投递队列 + 单飞锁
- [x] P1-9：`trimHeadUnpairedToolCalls` 修正删除边界（含 `trimHeadIdx`）；遇非标准消息停止推进
- [x] P1-11：主动 RAG 仅在最后一条标准消息为 user 时检索；结果改为前置 `SystemMessage` 并发射 `echo_system_inject`
- [x] P1-12：文档明确 `inferRound` 不承担审批门；对外统一 `append/resume` 驱动
- [x] P1-13：恢复契约 Javadoc 化；驱动异常落入 `RunStatus.error` + `errorMessage`
- [x] P1-14：`recommendSkills` 判空 `ragWorker` / `model`
- [x] P2-1：LRU 裁剪与固定工具识别使用 `LinkedHashSet` 去重 + 固定工具后缀常量判断
- [x] P2-2：统一状态机，仅在对外状态迁移点设置并发射事件；不再瞬时重置 `runStatus`
- [x] P2-3：`RagEmbeddingCache` 改为可注入；默认懒创建共享单例（移除字段级 daemon 线程 + 30s 全量落盘启动行为）
- [x] 附加修复：`HitlHistoryCompactor.truncateHistory` 替换消息回插循环 off-by-one（原 `i > 0` 漏插首条，改为 `i >= 0`
  ，与注释“保留系统消息/首条用户消息/最后用户消息”意图一致）

---

## 阶段 E：Demo 与基础验证（plan §7、§12）

- [x] `test/TestAgent.java.demo` 迁移到新 API：`createSession` + `append` / `appendMessage` + `onEvent`
  控制台回显 + `resolveApproval` / `resume`
- [x] Demo 覆盖手工验证路径：基础对话、审批拒绝/恢复、总结暂停/恢复、结构化输出
- [x] 单模块编译校验通过：`mvn -pl i2f-jdk/i2f-ai-std -am -DskipTests compile`（JDK 8：`C:\Java\jdk1.8.0_201`，离线 `-o`
  ，Reactor 33 模块 BUILD SUCCESS）
- [x] 新增独立测试工程 `i2f-tools/i2f-tools-hitl-test`：不纳入 `i2f-tools` 默认
  modules，通过 `<classifier>fat</classifier>` 依赖本地 install 的 `i2f-ai-std`
  等模块；含 `TestAgent` / `DateVo` / `HitlSmokeTest`，详见其 `readme.md`
- [x] 真实模型冒烟验证通过（JDK 8，DASHSCOPE 环境变量）：`chat`（多轮对话 + `get_current_datetime` 自动工具调用 + 事件序列与
  finish 状态）与 `structure`（DateVo 结构化返回成功）
- [x] 逐条核对 plan.md §12 验收检查项并全部勾选
- [x] 回写 plan.md 状态与 todo.md 进度
- [x] 2026-12-14 复核计划/待办与实现一致性并修正偏差：`inferRound` 消费时机调整为 `recycleToolMessage`
  之后、`mergeTopSystemMessage`/模型调用之前；`ensureRuntime` 触碰 `eventConsumers()` 懒初始化；`echo_lru_tools`
  改为发射最终暴露工具名列表；`echo_recycle_map` 条件对齐为 map 非空或变化；`filterTools` 尾部淘汰改为 O(n)
  迭代器裁剪；`toolManager.listTools()` 判空；同步修正 plan.md/todo.md 相关描述并重新编译校验
- [x] 2026-12-14 边界修复：`complete` 无有效消息时不触发推理并保留 `action`
  ；审批拒绝直接返回拒绝占位且不计入同参数失败熔断；工具任务内部异常生成错误占位（不再被误判为超时）；`drive`
  异常出口状态迁移与 `running` 复位同锁完成；单轮审批表/预执行表改为 `clear()` 清空；同步修正 plan/todo
  行数与措辞漂移并重新编译校验；配置模型环境变量后完成 `install` + `package` 回归，`chat` / `structure` 冒烟均通过
- [x] 2026-12-14 历史归档（ops openai summaryHistory 语义）：`HitlAgentSession` 新增 `historyList`
  及 `historyMessages()`/`historyList()`；`AiMessage` 新增 `copy()`
  接口方法，`UserMessage`/`SystemMessage`/`AssistantMessage`/`ToolMessage` 各自深拷贝，`ToolCallRequest`
  新增 `copy()`；`HitlMessage` 新增 `copy()` 委托内部 `AiMessage.copy()`；`HitlHistoryCompactor`
  在截断/压缩总结及总结重组替换 `messageList` 时仅归档被丢弃的消息（按对象身份去重），保证 `historyList + messageList`
  为完整会话历史；`ensureRuntime` 归一化 `historyList`
- [x] 2026-12-14 会话持久化：`HitlAgentSession` 新增 `sessionId` 字段与 `newSessionId()`
  （`UUID.randomUUID().toString().replace("-", "").toLowerCase()`），`createSession` 创建时赋值；新增
  `store/HitlAgentSessionStore` 接口（`store(HitlAgentSession)` / `load(String sessionId)`）与
  `store/DefaultHitlAgentSessionStore` 默认文件系统实现（存储路径
  `StdConst.RUNTIME_PERSIST_DIR/agent-sessions/{sessionId}/data.json`，UTF-8 JSON 序列化/反序列化，`sessionId`
  白名单校验防路径穿越，写前建目录，缺失文件 `load` 返回 `null`）；同步更新 plan/framework/quickstart 文档；
  本地验证 JSON 往返（消息/工具调用/历史归档/计数/映射）、默认路径生成与非法 `sessionId` 拦截均通过
- [x] 2026-12-14 正式化调整：`HitlAgentResponse` 重命名为 `HitlAgentSession`；`DefaultHitlAgentSessionStore` 使用
  Lombok `@Getter` 移除手写 getter；模块文档统一迁至 `docs/`（`plan.md` / `framework.md` / `quickstart.md` / `todo.md`）
- [x] 2026-12-14 固定 sessionId 持久化回归：测试工程 `HitlSmokeTest` 新增 `persist`
  模式（`sessionId=fixed-session-structure-001`，DateVo 结构化完成后 `DefaultHitlAgentSessionStore`
  保存→加载→状态等价校验→续跑「回复：收到」→再次保存/加载）；重新 `install` + `package` 后
  `persist` / `chat` / `structure` 三个模式退出码 0，`persist regression PASS`，日志无明文密钥

---

## 暂缓项：单元测试（按 D10，编码收尾后执行，plan §11）

- [ ] 测试环境：假 `AiModel` + 假 `ToolManager`（无网络依赖）
- [ ] `createSession` 初始化、空 ctx 兜底、`action` 字段
- [ ] `append` 空闲同步驱动 vs 运行中入队（并发模拟单飞、无丢失唤醒、无重复驱动）
- [ ] 安全边界：未配对 `assistant(tool_calls)` 不投递；回填后 FIFO 全量投递且 `echo_interject` 先于历史写入
- [ ] 总结轮独占：`summary` 消息 / `activeAction=summary` 不投递；`summary_done` 后 `resume` 解锁
- [ ] 审批：暂停载荷完整、拒绝项生效、拒绝/超时/异常均生成 tool 占位
- [ ] 单工具限额与同参数失败熔断占位
- [ ] 并行工具顺序（align 默认 true）与事件顺序一致
- [ ] 事件：seq 递增、消费者异常隔离、事件顺序与状态一致
- [ ] 结构化输出内部续跑与 `enableStructureResult=false` 行为
- [ ] `RunStatus.error` 路径与 `errorMessage`
- [ ] `extraToolList` 合并且同名覆盖
- [ ] `trimHeadUnpairedToolCalls` 边界、主动 RAG 前置 SystemMessage、`recommendSkills` 无 ragWorker 不 NPE、`ref://`
  回收映射与 `echo_recycle_map`

---

## 本轮明确不做（记录备查，plan §7 后续）

- [-] ops 适配层（`i2f-springboot-ops-starter`）：事件 → SSE / `ECHO_*` 翻译、`HitlOpenAiAdapter`、前端协议兼容、双轨灰度
- [-] `AiServiceDynamicProxyHandler` 按新基座重写迁移（本轮仅基座预埋 `complete` / `extraToolList` / 结构化返回）
- [-] 流式输出（打字机 / `AiStreamModel` 探测）
- [-] 多模态输入与工具多模态/特殊返回类型扩展点
- [-] 工具异步任务扩展点
- [-] 前端维持 / 后端维持双通道适配（基座已提供 `HitlAgentSessionStore` 抽象与 `DefaultHitlAgentSessionStore`
  文件持久化，见阶段 E 记录）
- [-] 标签过滤链、工具拦截器、中断开关（D8 明确不做）
