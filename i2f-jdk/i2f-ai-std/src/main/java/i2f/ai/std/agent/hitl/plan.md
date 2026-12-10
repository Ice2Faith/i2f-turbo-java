# HitlAgent 通用 Harness 基座 —— 现状与实施计划

> 状态：**M0 收尾**（快照 HEAD `f22d0dc29`）。`test/TestAgent.java.demo` 已在独立 Maven 工程跑通基础 ReAct 循环
> （工具调用 → 审批 → 执行 → 续推 → 总结续跑）。
> 范围：`i2f-ai-std` 的 `i2f.ai.std.agent.hitl` 内核；ops 适配层尚未动工。
> 目标：把 `OpenAiOpsController` + `assets/ops/open-ai/index.html` 里的通用逻辑下沉为可复用的 HITL Harness 基座。

---

## 0. 一句话结论

内核主干已可用：`prepare → next*` 驱动、`infer` 延迟一轮执行 `tool_calls`、审批 / 限额 / 总结 / 截断都有对外出口（
`RunStatus`）。
剩余工作分两类：

1. **内核细节纠错**：审批判定的 O(n·m) 索引化、顺序回填开关默认关闭时的结果顺序、头部配对裁剪 off-by-one、
   截断 / 总结分支重建 `resp` 的瞬时状态收口。
2. **接入能力**：事件/流式出口、会话运行态（单飞 + 插话队列）、Javadoc 化的恢复契约。

ops 适配层（事件实现、SSE、双轨灰度）仍属 M1 之后，当前只有内核 + demo。

---

## 1. 已落地能力

| 组件 / 方法                            | 能力                                                                                                                                                           |
|------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `HitlAgent.prepare(request, ctx)`  | 初始化 `HitlAgentResponse`（`runStatus=finish`、空 `toolList`），`ctx` 为 `null` 时兜底新建                                                                                |
| `HitlAgent.next(resp, append)`     | 以 `resp.messageList + append.messageList` 与 `resp.context` 重新进入 `generate`；强交互/恢复的默认入口                                                                       |
| `HitlAgent.generate(request, ctx)` | 循环编排，六个对外出口：`interrupted` / `limited`(推理上限) / `limited`(工具上限) / `summary_done` / `approval` / `finish`；截断命中的 `continue` 为内部续跑，不对外                            |
| `HitlAgent.infer(request, ctx)`    | 单轮流水线：消息转换 → 工具装载 → 技能注入 → 主动 RAG → 执行上一轮 `tool_calls`（审批 / 外部预执行 / 并行池 / 幂等跳过 / 超时占位）→ 回收 → system 合并置顶 → 模型推理 → 返回快照                                       |
| `HitlAgentContext`                 | 开关与计数：tools / parallel / alignOrder / mergeTopSystemMessage / skills / rag / truncate / summary / recycle / 超时秒数 / infer&tool 限额 / 审批表 / 预执行表 / `recycleMap` |
| `HitlAgentResponse`                | `messageList` + `toolList` + `context` + `runStatus`；`RunStatus` 6 个常量                                                                                       |
| `HitlMessage` / `HitlRequest`      | user / assistant / system / tool 四种标准类型，外加扩展类型 `summary`（`fromSummary` 生成总结指令）；`HitlRequest` 提供 `system()` / `user()` 快捷构造                                   |
| `tool.*`                           | `HitlToolCallApproval`（id + 拒绝标记 + 拒绝原因）、`HitlToolPreCalledResult`（外部预执行结果）                                                                                  |

工具执行：`toolManager`（`support` 校验 + `callTool`）+ `ToolCallContextHolder` 线程上下文；并行池为
`ThreadPoolExecutor`（`CallerRunsPolicy`）；`latch.await(ctx.toolCallMaxWaitTimeoutSeconds)`（默认 300s）兜底，
超时未回收的调用补 `[warn] tool execute timeout!` 占位以保证 `tool_calls`/`tool` 配对；`enableAlignToolCallResultOrder`
（默认 `false`）决定是否按 `tool_calls` 顺序回填；工具结果非 `CharSequence` 一律 `jsonSerializer` 序列化——基座内不含任何
ops 专有类型。

### 1.1 不可"优化"的契约（改动前必读）

1. `infer` 执行的是**历史末条 `assistant(tool_calls)` 中记录的工具调用**，不是本轮模型输出的 `tool_calls`。
   授权窗口天然存在于两次 `infer` 之间；改成"拿到本轮 `tool_calls` 就地执行"= HITL 语义消失。
2. **已执行的调用幂等跳过**：`callTools` 从尾部向前连续扫描 `tool` 消息收集 id，遇 `assistant` 即停；命中 id 直接跳过。
   总结轮续跑、审批后续跑都依赖这一点。
3. 运行状态全部挂在 `HitlAgentResponse` 上（`messageList` + `context`，含计数、`recycleMap`、审批表）。
   外部再次进入必须回传上一次的 `resp`，不能拿原始历史重来，否则计数归零、`ref://` 句柄失效、审批依据丢失。
4. 审批表 / 预执行表只活一轮：`infer` 结束时清空 `ctx.toolCallApprovalList` 与 `ctx.toolPreCalledResultList`，只保留计数与
   `recycleMap`。`approval` 出口时审批表已为每个调用预置条目（`AUTO` 工具 `reject=false`，其余 `reject=true`），
   外部只需把批准的条目移除或置 `reject=false`，拒绝项保留 `reject=true` 并写 `rejectReason`。

### 1.2 独立工程验证（已通过）

`test/TestAgent.java.demo`（`.demo` 后缀，不参与编译，约 240 行）在独立 Maven 工程中手工跑通：

- 驱动方式仅两行：`prepare(...)` + 循环 `next(resp, append)`，与未来 ops 适配层的调用方式一致
- 技能：`SkillsHelper.scanFileSystemSkills()` → system 注入
- RAG：`HttpOpenAiRagEmbeddingModel` + `InMemoryRagEmbeddingStore` / `InMemoryRagDocumentsStore`，并注册 `RagTools`
- 工具：`ContextAppToolManager` + `JsonSchemaAnnotationResolver` 注册 `LocalFileTools` / `CommandTools` /
  `RecycleTools` / `DatetimeTools` / `RagTools`（工具来自 ops 包，但通过 `ToolManager` 注入，基座零依赖）
- 审批：`approval` 状态 → 跳过 `reject=false` 的自动通过项，其余逐条 `Radio`（批准 / 拒绝）→ 拒绝项回填
  `HitlToolCallApproval(reject=true, reason)` → `next` 继续
- 总结：`summary_done` 状态 → 打印压缩结果 → `next` 续跑（覆盖 `resolvedSummaryResult` 的裁剪与 `continue` 指令）
- 模型：`DashScopeMultiModel`（`deepseek-v4.1-flash`）阻塞式 `generate`，无流式

未覆盖：流式打字机、事件回显、插话队列、会话单飞、真并发下的结果顺序、异常路径（`RunStatus.error`）。

---

## 2. 缺陷与进度看板

### 2.1 看板

| 编号    | 缺陷                             | 状态                                                                           |
|-------|--------------------------------|------------------------------------------------------------------------------|
| P0-2  | 审批策略（tag 判定 / 判空 / 未匹配工具 / 索引） | 🟡 fail-closed 已修（未匹配工具 → 需审批，`toolManager` 判空）；双重循环 O(n·m) 未索引化             |
| P0-4  | 并行工具结果顺序不确定                    | 🟡 `enableAlignToolCallResultOrder` 开启时按调用序回填；默认关闭时按 `ConcurrentHashMap` 迭代序 |
| P0-5  | 无可观测出口（事件/流式）                  | ⬜ 未处理                                                                        |
| P0-6  | 无会话/运行态载体                      | 🟡 `prepare`/`next` 给出外部驱动契约；无单飞锁、插话队列、待审批集合                                 |
| P1-9  | 头部配对裁剪 off-by-one / 误删非 std 消息 | ⬜ 未处理                                                                        |
| P1-10 | 缺内置 `ref_content` 工具           | ⬜ 未处理                                                                        |
| P1-11 | 主动 RAG 注入位置在用户指令之后             | ⬜ 未处理                                                                        |
| P1-12 | 审批不全即执行（`infer` 直调路径）          | 🟡 强交互已改由 `next → generate` 覆盖，直调 `infer` 不再推荐，但仍未收紧                         |
| P1-13 | 恢复契约未 Javadoc 化、`error` 未使用    | 🟡 入口已提供，文档与异常出口待补                                                           |

已关闭：P0-1（`generate` 的 `ctx` null 兜底）、P0-3（`prefillContextRecycleMap` 自我覆盖）、
P0-7（截断分支 `continue` 绕过审批 —— 审批判定已前移到 `continue` 之前）、P1-7（`maxToolCallCount` 超限空转）、
P1-8（ops 副作用类型硬编码 —— 基座只做 JSON 序列化，已无 ops 类型引用）、`RunStatus.interrupted` 大小写、
`summary_done` 缺失、审批未匹配工具 fail-open、总结轮 `tool_calls` 与 tool 消息配对剥离。

### 2.2 未关闭项详情

1. **P0-2 审批残余**：`onToolCallsApproval` 已对未匹配工具 fail-closed（`needApproval` 默认 `true`，`toolManager`
   为 `null` 时同样要求审批），但仍是 `toolCalls × listTools()` 双重循环 O(n·m)，应建 `Map<String, ToolDefinition>` 索引。
2. **P0-4 结果顺序**：`enableAlignToolCallResultOrder=true` 时按 `tool_calls` 顺序回填（并先移除已提前进入历史的
   `tool` 消息再重填）；`false`（默认）时按结果 `Map` 的迭代序追加，既非完成序也非调用序 → 严格要求的 provider 必须打开开关。
3. **P0-5 可观测出口**：无事件/监听器；`AiModel` 只有阻塞式 `generate(AiRequest)`，类型层无流式方法。
   `HttpOpenAiModelStreamApi`（`i2f-ai-rest-openai`）已提供 SSE chunk 迭代器，可作为 M1 流式实现的搬运素材，但类型层
   仍缺 `AiStreamModel`。ops 的 SSE 打字机、`echo_progress`、`echo_tool` 全部无法复用。
4. **P0-6 会话运行态**：单飞锁、插话队列、待审批集合、总结归档仍无载体；`HitlAgentContext` 只有计数与开关。
   没有它，"安全边界投递插话"与"暂停-恢复"都无法落地。
5. **P1-9 边界裁剪**：`trimHeadUnpairedToolCalls` 的删除循环 `for (i < trimHeadIdx)` 少删一位，头部会残留未配对 `tool`
   消息；且遍历时不因非 std 类型（`summary`）中断，会把头部 summary 一并删掉。需补单测锁定行为。
6. **P1-10 回收协议**：`ref://` 与 `ref_content` 已是基座常量，但工具实现靠外部（ops 的 `RecycleTools`）提供 →
   基座应自带或强制校验存在，否则回收后无法回查。
7. **P1-11 主动 RAG**：检索结果以 `UserMessage` 追加在本次 `modelReq` 末尾（不进入 `ret.messageList`），模型看到的
   "最后一条消息"变成检索结果而非用户指令 → 改为 `SystemMessage` 前置或独立标记。
8. **P1-13 恢复契约**：`prepare`/`next` 语义、`resp` 必须回传的要求尚未写进 Javadoc；`RunStatus.error` 已定义但无使用点
   （异常仍直接抛给调用方）。

---

## 3. 目标架构：三层职责切分

### 3.1 基座（`i2f-ai-std`，零 ops 依赖）

```
i2f.ai.std.agent.hitl
├─ HitlAgent                        // 单轮流水线(infer) + 循环编排(generate) + 外部驱动(prepare/next)  ✅
├─ HitlSession                      // 新增：messages + ctx + 插话队列 + 待审批 + 运行态
├─ event/HitlEventListener          // onProgress / onDelta / onToolCall / onToolResult
│                                   // / onUsage / onInterject / onApprovalRequired
├─ interject/HitlInterjectQueue     // 队首 peek/take + 安全边界判定
├─ approval/HitlApprovalPolicy      // tool tags → AUTO / REQUIRE_APPROVAL / REJECT（替换当前 protected 钩子）
├─ prompt/HitlPromptInjector        // system 注入链（技能/RAG/事实/AGENTS/总结提示）
├─ stream/AiStreamModel             // 新增 extends AiModel，基座只做 instanceof 探测
└─ codec/HitlContextCodec           // ctx 序列化往返（无状态强交互模式）
```

### 3.2 适配层（`i2f-springboot-ops-starter`，尚未开始）

```
i2f.springboot.ops.openai.hitl
├─ HitlOpenAiAdapter                // OpenAiOperateDto/OpenAiMessageVo ↔ HitlRequest/HitlMessage/Context
├─ OpenAiStreamingHitlModel         // SSE 实现（搬现有 HttpRequest + 流解析代码）
├─ OpsHitlEventListener             // SseEmitter + transfer 加密 + withAttr(ECHO_*)
├─ injectors/                       // Truth / LoopEngineering / AgentsMarkdown / SkillRecommend
│                                   // / LruToolSelector / SessionRecord / MergedSystemMsg
└─ pre-called/WebjsToolResultProvider
```

### 3.3 切分原则

> **凡是在 `OpsOpenAiConsts` 里出现过 `ECHO_*` 名字的，都是适配层的事。**

基座只认识 `onEcho(String type, Object payload)`，这样可零依赖复用于：后端定时任务、MCP 服务、A2A Agent、CLI 等弱交互场景。

参考规模（下沉收益量级）：`OpenAiOpsController.stream()` 约 1.1k 行，`index.html` 的 ReAct 循环 + 单飞调度 + 插话队列约
900 行。

---

## 4. 对外契约

### 4.1 `RunStatus`（`HitlAgentResponse.RunStatus`，`String` 常量）

| 常量             | 语义                                               | 现状                 |
|----------------|--------------------------------------------------|--------------------|
| `finish`       | 末条 assistant 无 `tool_calls`，正常结束                 | ✅                  |
| `approval`     | 存在未决审批，本轮退出；外部回填 `toolCallApprovalList` 后 `next` | ✅                  |
| `summary_done` | 总结轮完成；外部可打印/归档压缩结果后 `next` 续跑                    | ✅（demo 即此模式）       |
| `limited`      | 推理次数或工具次数撞线                                      | ✅                  |
| `interrupted`  | 线程被中断                                            | ✅                  |
| `error`        | 异常退出                                             | ⬜ 已定义未使用（当前异常直接抛出） |

常量命名统一为小写下划线。后续可评估升级为 `enum` + `code`，避免字符串拼写风险。

### 4.2 `prepare` / `next`（外部驱动契约）

```
prepare(request, ctx) → resp{ messageList = request.messageList, ctx, toolList = [], runStatus = finish }

next(resp, append)    → generate(resp.messageList + append.messageList, resp.context)
                        // append 为 null / 空：等价"继续跑"（审批后续跑、总结后续跑皆如此）
```

契约要点：`resp` 是唯一的状态载体，必须原样回传；`next` 内部重新拷贝消息列表，外部持有的 `resp` 不会被就地篡改。
该语义待写入 Javadoc（P1-13）。

### 4.3 `infer`（单轮 / 无状态 / 幂等）

```
1) ctx 兜底 + 回收映射归一化
2) 注入 ToolCallContextHolder（request / ctx / modelReq / ret）
3) 消息转换（HitlMessage → AiMessage）、工具装载、技能 system 注入（add(0, ...)）、主动 RAG 注入（末位 UserMessage）
4) 执行历史末条 assistant(tool_calls)：审批 / 外部预执行 / 内部执行（并行池）/ 已完成幂等跳过 / 超时占位
5) 回收（ToolMessage 内容 + ToolCall 参数 → ref://）
6) system 合并置顶（enableMergeTopSystemMessage，默认关闭：包裹 <system_scope>，仅作用于本次 modelReq）
7) 模型推理（阻塞式 AiModel）
8) 返回全量快照 + toolList；清空审批表与预执行表，保留计数与 recycleMap
```

明确**不做**的事：截断、总结、循环、插话。

现状差距：

-
    4) 审批不全会逐项跳过并继续推理（P1-12，直调 `infer` 才会遇到）
- 安全边界插话**未实现**（P0-5 / P0-6 依赖）
-
    8) 返回的是**全量快照**（`request.messageList + 本轮新增`），不是 delta；`runStatus` 不由 `infer` 设置

### 4.4 `generate`（循环 / 有状态）

```
init resp
loop {
    Thread.isInterrupted()                  → interrupted → break
    inferCount  >= maxInferCount            → limited     → break
    toolCount   >= maxToolCallCount         → limited     → break
    inferCount++
    resp = infer(req, ctx); req = resp.messageList; ctx = resp.context
    toolCount   >= maxToolCallCount         → limited     → break
    msg = resp.last().toAiMessage()
    resolvedSummaryResult(req)              → summary_done → break   // 总结在循环内产生、对外可见
    truncateOrCompressMessageList(req, ctx) → 命中则重建 resp 并记 hasCompressed
    msg 的 tool_calls 需审批                 → approval     → break   // 审批判定在截断之后、continue 之前
    hasCompressed                           → continue              // 内部续跑，不对外回传
    msg 为无 tool_calls 的 assistant          → finish       → break
}
```

待办：初始化逻辑与 `prepare` 重复，可合并；截断分支重建的 `resp.runStatus` 取自 `infer`（未设置，恒为 `null`），
仅内部瞬时态，需在收口时统一。

### 4.5 两种交互模式共用内核

| 模式  | 驱动方    | 使用的方法                     | 现状                 |
|-----|--------|---------------------------|--------------------|
| 强交互 | 前端逐轮驱动 | `prepare` → 循环 `next`     | demo 已验证（无流式、无插话）  |
| 弱交互 | 服务端闭环  | `next`（`append=null` 即续跑） | 内核可达，缺单飞锁与插话队列（M2） |

---

## 5. 已知技术风险：多模态会丢内容

`UserMessage` / `ToolMessage` 只有 `text` + `transient rawMessage`。ops 的视觉图片（`OpenAiRichUserMessage`）、附件清单，
经 `HitlMessage → AiMessage` 转换后**只剩文本**。基座若要支持多模态必须留逃生舱（见 §8 决策 3）。

---

## 6. 实施路线

### M0：内核纠错（单文件 `HitlAgent`，风险最低）—— 收尾中

已完成：`prepare`/`next`、`summary_done` 出口、审批判定前移到截断之前（P0-7）、未匹配工具 fail-closed、
审批表按调用预置条目、工具结果顺序对齐开关与超时秒数配置、超时占位结果（P0-4）、总结轮剥离末条 `tool_calls`、
system 合并置顶、截断"未达上限不处理"早退、`toolManager` 判空、`RunStatus` 命名统一、独立工程 demo 跑通。

剩余（按风险从低到高）：

- ⬜ `onToolCallsApproval`：`Map<String, ToolDefinition>` 索引替换双重循环（P0-2 残余）
- ⬜ `trimHeadUnpairedToolCalls` off-by-one 修正 + 非 std 类型中断（P1-9）
- ⬜ `generate` 初始化复用 `prepare`；截断分支重建 `resp` 的瞬时 `runStatus` 收口
- ⬜ `prepare`/`next` 的 Javadoc 化（P1-13）；`generate` 外层 `catch` 设置 `RunStatus.error`
- ⬜ 单测：`HitlAgentTest` + 假 `AiModel` + 假 `ToolManager`，覆盖空 ctx、全拒绝、并行顺序（开关开/关）、限额、超时占位、
  `ref://` 回查、`approval → 恢复`、`summary_done → 续跑` 完整回合

### M1：解耦扩展点（让内核具备替换 controller 的能力）

- 抽出 `HitlEventListener` / `HitlApprovalPolicy` / `HitlPromptInjector` / `AiStreamModel`（新增接口，不动 `AiModel`）
- ops 侧实现 `HitlOpenAiAdapter` + `OpsHitlEventListener`
- **只做影子对比**：同一请求走老路径与新路径，比对 `completion` 报文（复用现成的 `ECHO_REQUEST_PAYLOAD` 输出）

### M2：会话与单飞（弱交互闭环）

- `HitlSession` + `HitlInterjectQueue` + 每 session 串行锁
- 补齐前端 `drainSessionContinues` 与后端 `isInterjectSafeBoundary` 的服务端等价物

### M3：ops 接入（双轨灰度）

- 配置 `i2f.springboot.ops.open-ai.engine=legacy|hitl`，`/stream` 内部二分
- `generate` 模式先服务新场景（后台任务、MCP 直连），不碰运维页入口，避免回归现有插话/总结/授权链路

### M4：收敛

- 老路径下线、controller 瘦身
- 前端若切到 `next`，`_sessionRuntimeMap` 中的 `pendingContinues / drainTimer / pendingInterjectEcho / interjectRetry*`
  整套可删（约 300 行净收益）

---

## 7. 回归不变式（迁到服务端后必须逐条守住）

1. `assistant(tool_calls)` 后必须紧跟**同序**的 tool 消息，中间不得插入任何插话/系统消息。
2. 插话只在"工具结果已补齐"的安全边界插入，且**先回显后转换**（`convertOpenAiUserMessage` 会改写 `user.content`）。
3. `summary` 轮独占：该轮及其工具续跑轮都不投递插话。
4. 同一 session 任意时刻只有一个 `infer` / `generate` 在跑（单飞）。
5. 本轮结束未回显的插话必须退回队首并限次重试，不能静默丢弃。
6. 系统消息注入使用 `add(0, ...)`，后插入的排在更前面 —— 需利用好 KvCache，相对稳定的内容应排在更前面。
7. 传回前端的对象不应挂自定义字段（`OpenAiMessageVo` 反序列化对未知属性可能严格失败），重试计数等运行时状态只能留在后端。
8. 请求序列化不得出现空 `tool_calls` 数组（已在 `OpenAiMessageHelper` 归 `null`，禁止回退）。

---

## 8. 待拍板的三个决策（含推荐）

### 决策 1：状态归属

- 选项 A：服务端有状态会话
- 选项 B：客户端往返（像 `recycleMap` 那样把 ctx 快照给前端）

**推荐**：内核双支持；ops 先走往返（前端历史本就在客户端），`generate` 场景才用服务端会话。

### 决策 2：流式

- 选项 A：扩展 `AiModel` 增加流式方法
- 选项 B：基座不动，ops 适配层自己做回调

**推荐**：**新增** `AiStreamModel extends AiModel`，内核只做 `instanceof` 可选探测，不动现有实现，零回归。

### 决策 3：多模态

- 选项 A：给 `HitlMessage` 加 `Object raw` 逃生舱
- 选项 B：升级 `UserMessage` 支持 content parts

**推荐**：先加逃生舱（约 1 天工作量，零回归），M4 再评估升级 `UserMessage`；否则视觉、附件两条链路在基座里必然丢内容。

---

## 9. 下一步动作（M0 收尾）

仍只动 `HitlAgent` 一个文件（外加 `prepare`/`next` 的 Javadoc）：

1. `onToolCallsApproval`：`Map<String, ToolDefinition>` 索引替换双重循环（P0-2）
2. `trimHeadUnpairedToolCalls` 删除边界修正 + 保留头部非 std 消息（P1-9）
3. `generate` 初始化改为复用 `prepare`；截断分支重建 `resp` 的 `runStatus` 收口
4. `prepare`/`next` 补 Javadoc（`resp` 必须回传、审批表/预执行表一次性）；`generate` 外层 `catch` 设置 `RunStatus.error`
5. 补 `HitlAgentTest`（假 `AiModel` + 假 `ToolManager`）：空 ctx、全拒绝、并行顺序（开关开/关）、限额、超时占位、
   `ref://` 回查、`approval → 恢复`、`summary_done → 续跑`

完成后回填 §1 能力表与 §2.1 看板，并把 demo 已验证/未覆盖清单同步到 §1.2。
