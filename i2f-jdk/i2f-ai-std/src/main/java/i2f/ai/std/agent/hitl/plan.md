# HitlAgent 通用 Harness 基座 —— 分析与实施计划

> 状态：**M0 部分完成**（commit `f7952374`：`RunStatus` + 审批钩子 + 3 项缺陷修复，进度见 §2.1 看板）
> 范围：`i2f-ai-std` 的 `i2f.ai.std.agent.hitl` 内核 + `i2f-springboot-ops-starter` 的 open-ai 适配层
> 目标：把 `OpenAiOpsController` + `assets/ops/open-ai/index.html` 中的通用逻辑下沉为可复用的 HITL Harness 基座

---

## 0. 一句话结论

`HitlAgent.infer()` 的骨架方向是对的（"延迟一轮执行 tool_calls"天然构成授权窗口）。`generate()` 已补齐 `RunStatus`
与审批钩子，HITL 暂停-恢复的主干打通；剩余三块关键缺口是**可观测出口（事件/流式）、会话运行态、审批策略细节**，
补齐后即可承接 ops 的强交互链路。下一步按 §2.1 看板推进 M0 剩余项（工具结果顺序 + 审批 fail-closed + 测试）。

---

## 1. 现状判定

### 1.1 已有能力

| 部分                   | 已实现                                                                                                                                                                     | 评价                                  |
|----------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------|
| `HitlAgent.infer`    | 消息/工具/技能/主动 RAG 注入，`ToolCallContextHolder` 桥接，上一轮 `tool_calls` 执行，审批 + 外部预执行结果，并行工具池，ToolMessage/Arguments 回收                                                           | 骨架可用，语义正确                           |
| `HitlAgent.generate` | 轮次计数、限制/中断退出、`RunStatus`、审批钩子 `onToolCallsApproval`、截断/总结钩子                                                                                                             | 主干成型，策略细节与恢复契约待补（§2）                |
| 支撑类                  | `HitlRequest` / `HitlMessage` / `HitlAgentContext` / `HitlAgentResponse` / `tool.HitlToolCallApproval` / `tool.HitlToolPreCalledResult` / `HitlAgentResponse.RunStatus` | 结构与 ops 的 `OpenAiMessageVo` 对齐，方向正确 |

### 1.2 关键契约（必须写进 Javadoc，否则必被误改）

`infer()` 执行的是**历史末条 `assistant(tool_calls)` 中记录的工具调用**，而不是本轮模型返回的 tool_calls。

- 这是 HITL 的核心：授权窗口天然存在于两次 `infer` 之间。
- 因此 `infer` 的语义是：`补上一轮工具结果 → 再推理`。
- 不允许把它"优化"成"拿到本轮 tool_calls 就地执行"，否则授权窗口消失。

### 1.3 ops 现有实现规模（下沉收益的量化参考）

- `OpenAiOpsController`：1813 行，其中 `stream()` 主流程约 1100 行（`L637-L1742`）。估计 **55% 可下沉**。
- `index.html`：5086 行，其中 ReAct 循环 + 单飞调度 + 插话队列约 900 行（`L3100-L4220`）。估计 **2/3 可被 `generate` + 事件替代
  **。

---

### 1.4 变更记录

| 提交                                                 | 内容                                                                                                                                                                                  |
|----------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `f7952374` feat(ai): ai hitl agent from ops openai | `generate` 增加 `RunStatus` 与限制/中断退出；新增 `onToolCallsApproval` 审批钩子（按 `AiTags.AUTO_VALUE` 标签判定）；修复 `prefillContextRecycleMap` 自我覆盖；`HitlAgentResponse` 增加 `runStatus` 与 `RunStatus` 常量 |

> 本文件随 `i2f.ai.std.agent.hitl` 包代码变更同步更新，进度以 §2.1 看板为准。

---

## 2. 必须优先修复的缺陷

### 2.1 进度看板

| 编号    | 缺陷                                | 状态                                      |
|-------|-----------------------------------|-----------------------------------------|
| P0-1  | `generate()` 对 `_ctx == null` NPE | ✅ 已修复                                   |
| P0-2  | HITL 语义被架空（无审批策略、无暂停出口）           | 🟡 部分修复（钩子 + 状态已有，策略待补）                 |
| P0-3  | `prefillContextRecycleMap` 自我覆盖   | ✅ 已修复                                   |
| P0-4  | 并行工具结果顺序不确定                       | ⬜ 未处理                                   |
| P0-5  | 无可观测出口（事件/流式）                     | ⬜ 未处理                                   |
| P0-6  | 无会话/运行态载体                         | ⬜ 未处理                                   |
| P1-7  | `maxToolCallCount` 超限空转           | ✅ 已修复                                   |
| P1-8  | ops 专有副作用类型硬编码                    | ⬜ 未处理                                   |
| P1-9  | 截断边界对非 `stdTypes` 不安全             | ⬜ 未处理                                   |
| P1-10 | 缺内置 `ref_content` 工具              | ⬜ 未处理                                   |
| P1-11 | 主动 RAG 消息位置影响边界判定                 | ⬜ 未处理                                   |
| P1-12 | 审批不全即执行                           | 🟡 部分修复（`generate` 路径已拦住，`infer` 路径未收紧） |
| P1-13 | 中断后的恢复契约未定义                       | ⬜ 未处理（见 §4.3）                           |

### 2.2 P0（阻塞基座，M0 修）

1. ✅ **已修复：`generate()` 对 `_ctx == null` 直接 NPE**
   `generate` 入口已统一兜底（`L170`）：`HitlAgentContext ctx = _ctx == null ? new HitlAgentContext() : _ctx;`

2. 🟡 **部分修复：HITL 语义在 `generate()` 中被架空**
   原 TODO 效果是"塞一个空审批表 → 全部放行"。现已补 `onToolCallsApproval(toolCalls, ctx)`（`L255-L275`）：
   工具 tag 不含 `AiTags.AUTO_VALUE` 即判定需审批，置 `RunStatus.approval` 并退出循环，等外部回填授权后再进入。
   遗留问题（需在 M0 收尾）：
    - `toolManager.listTools()` 未判空 → `toolManager` 未注入时 NPE（`infer` 内是判空容错的，此处没有）
    - **fail-open 风险**：工具名在 `listTools()` 中找不到时，双重循环直接跳过，最终返回 `false`（自动放行）。HITL 应
      fail-closed
    - 双重循环 O(n*m)，建议改用 `Map<String, ToolDefinition>` 索引
    - 空 `toolCallApprovalList` 只是占位，实际授权内容必须由外部调用方回填

3. ✅ **已修复：`prefillContextRecycleMap` 自我覆盖**
   原实现先用空 map 覆盖 `ctx.recycleMap`，再从这个空 map 往外拷贝，导致每轮回收引用全部丢失、`ref://` 句柄无法回查。
   现改为先取旧 map 再替换（`L523-L541`）。

4. ⬜ **未处理：并行工具结果顺序不确定**
   `L662-L663`：并发任务直接 `add` 到消息列表，tool 消息顺序 = 任务完成顺序。
   → 严格实现的 provider 要求 tool 消息与 `tool_calls` 同序。应改为按 call index 预分配槽位（`ToolMessage[] slots`）后顺序回填。

5. ⬜ **未处理：没有任何可观测出口**
   无事件/监听器；`AiModel` 只有阻塞式 `generate(AiRequest)`。
   → ops 的 SSE 打字机、`echo_progress`、`echo_tool` 全部无法复用，基座接不进 UI。

6. ⬜ **未处理：没有会话/运行态载体**
   单飞锁、插话队列、待审批集合、总结归档，目前全在前端 `_sessionRuntimeMap` 里。
   `HitlAgentContext` 只有计数与开关，缺"运行态"。
   → 没有它，`安全边界投递插话` 与 `暂停-恢复` 都无法实现。

### 2.3 P1（M1 处理）

7. ✅ **已修复：`maxToolCallCount` 超限空转**
   现于循环入口（`L192-L197`）与推理后（`L215-L220`）各做一次检查，命中即返回 `RunStatus.limited`。
8. ⬜ 工具返回的 `TmpFileTools.FileAttachMessage` / `AsyncTaskMessage` 是 ops 专有副作用类型，硬编码进基座会绑死模块依赖 →
   抽
   `HitlToolResultProcessor`。
9. ⬜ `trimHeadUnpairedToolCalls` / `removeEffectHeadMessage` 对非 `stdTypes`（如 `summary`）消息的边界计算不安全，存在误删整段的可能，需补测试确认。
10. ⬜ 回收协议 `ref://` 缺内置的 `ref_content` 工具（目前靠 ops 的 `RecycleTools` 提供）→ 基座应自带或强制校验存在。
11. ⬜ 主动 RAG 结果以 `UserMessage` 追加到消息末尾，会改变"最后一条用户消息"的位置，影响总结/截断的边界判定 → 建议改为
    `SystemMessage` 前置或独立标记。
12. 🟡 审批缺失时当前实现会"跳过未审批项继续推理"，应收紧为"一个工具都不执行，直接返回 `WAITING_APPROVAL`"。
    `generate` 路径已通过循环退出满足；`infer` 被直接调用（强交互模式）时仍会逐项跳过，需要同样的前置判定。
13. ⬜ `generate` 中断后的恢复契约未定义（外部必须回传 `resp.getMessageList()` 与 `resp.getContext()`），详见 §4.3。

---

## 3. 目标架构：三层职责切分

### 3.1 基座（`i2f-ai-std`，零 ops 依赖）

```
i2f.ai.std.agent.hitl
├─ HitlAgent                        // 只做：单轮流水线(infer) + 循环编排(generate)
├─ HitlSession                      // 新增：messages + ctx + 插话队列 + 待审批 + 运行态
├─ HitlRunStatus                    // 新增：本轮结局枚举
├─ event/HitlEventListener          // onProgress / onDelta / onToolCall / onToolResult
│                                   // / onUsage / onInterject / onApprovalRequired
├─ interject/HitlInterjectQueue     // 队首 peek/take + 安全边界判定
├─ approval/HitlApprovalPolicy      // 按 tool tags → AUTO / REQUIRE_APPROVAL / REJECT
├─ tool/HitlToolResultProcessor     // 工具返回值 → 文本 + 副作用事件
├─ prompt/HitlPromptInjector        // system 注入链（技能/RAG/事实/AGENTS/总结提示）
└─ codec/HitlContextCodec           // ctx 序列化往返（无状态强交互模式）
```

### 3.2 适配层（`i2f-springboot-ops-starter`）

```
i2f.springboot.ops.openai.hitl
├─ HitlOpenAiAdapter                // OpenAiOperateDto/OpenAiMessageVo ↔ HitlRequest/HitlMessage/Context
├─ OpenAiStreamingHitlModel         // AiModel 的 SSE 实现（搬现有 HttpRequest + 流解析代码）
├─ OpsHitlEventListener             // SseEmitter + transfer 加密 + withAttr(ECHO_*)
├─ injectors/                       // Truth / LoopEngineering / AgentsMarkdown
│                                   // / SkillRecommend / LruToolSelector
│                                   // / SessionRecord / MergedSystemMsg
├─ processors/                      // TmpFileResult / AsyncTaskResult
└─ pre-called/WebjsToolResultProvider
```

### 3.3 切分原则

> **凡是在 `OpsOpenAiConsts` 里出现过 `ECHO_*` 名字的，都是适配层的事。**

基座只认识 `onEcho(String type, Object payload)`。这样基座可零依赖复用给：后端定时任务、MCP 服务、A2A Agent、CLI 等弱交互场景。

---

## 4. infer / generate 契约

### 4.1 状态枚举（实现版）

已落地为 `HitlAgentResponse.RunStatus`（`interface` 内 `String` 常量）与 `HitlAgentResponse.runStatus` 字段：

| 常量                 | 语义                             | 现状                                               |
|--------------------|--------------------------------|--------------------------------------------------|
| `finish`           | 末条 assistant 无 tool_calls，正常结束 | ✅ 已使用                                            |
| `approval`         | 存在未决审批，本轮退出，等外部回填授权后再进入        | ✅ 已使用                                            |
| `limited`          | 推理次数或工具次数撞线                    | ✅ 已使用                                            |
| `interrupted`      | 线程被中断                          | ✅ 已使用，但字面量写成 `"Interrupted"`，大小写与其它常量不一致         |
| `error`            | 异常退出                           | ⬜ 已定义未使用（当前异常直接抛出，由调用方捕获）                        |
| `summary_done`（待补） | 总结轮完成，外部据此归档并裁剪历史              | ⬜ 缺失；总结目前由 `resolvedSummaryResult` 在循环内部消化，对外不可见 |

建议：常量全部统一为小写下划线（修正 `Interrupted`），并评估直接升级为 `enum` + `code` 字段，避免字符串拼写风险。

### 4.2 `infer`（单轮 / 无状态 / 幂等）

```
1) 归一化 + 注入（system / 技能 / RAG / prompt injectors）
2) 定位末条 assistant(tool_calls)
3) 审批 / 外部预执行 / 内部执行
   └─ 若审批不全 → 一个工具都不执行 → 直接返回 WAITING_APPROVAL
4) recycle（ToolMessage / Arguments）
5) 安全边界插话（仅当 tool_calls 与 tool 已配对完整）
6) 模型推理（可流式，走可选 AiStreamModel）
7) 返回 delta（新增消息） + toolList + status
```

明确**不做**的事：截断、总结、循环。

现状对照：

-
    1) / 2) / 4) / 6)：已实现
- 3)：已实现；但审批缺失时会逐项跳过并继续推理（P1-12）
- 5)：**未实现**（P0-6，需等 `HitlSession` + 插话队列）
- 7)：当前返回的是**全量快照**（`request.messageList + 本轮新增`），不是 delta；`toolList` 已返回，`runStatus` 只在 `generate`
  路径上设置，`infer` 直调时为 `null`

### 4.3 `generate`（循环 / 有状态）

已实现版本（`L168-L253`）：

```
初始化 resp(messageList = request.messageList, context = ctx, runStatus = finish)
loop {
    Thread.interrupted              → runStatus = interrupted  → break
    currentInferCount   >= maxInferCount  → runStatus = limited  → break
    currentToolCallCount >= maxToolCallCount → runStatus = limited → break
    currentInferCount++
    resp = infer(req, ctx)
    req  = new HitlRequest(resp.messageList)   // 全量快照
    ctx  = resp.context
    resolvedSummaryResult(req)      → continue（总结轮在循环内部消化）
    工具次数超限                       → runStatus = limited  → break
    末条 assistant 无 tool_calls      → runStatus = finish   → break
    truncateOrCompressMessageList(req, ctx)
    onToolCallsApproval(toolCalls, ctx) == true  → runStatus = approval → break
}
```

#### 恢复契约（P1-13，当前未定义）

`generate` 在 `approval` / `limited` / `interrupted` 处返回后，**运行状态全部挂在下发的对象上**：

- `HitlAgentContext`：`currentInferCount` / `currentToolCallCount` / `recycleMap` / 待审批列表
- `HitlMessage` 列表：已执行工具的 tool 消息、以及截断后的结果

因此外部再次进入时必须传入 `resp.getMessageList()` 与 `resp.getContext()`，**而不是原始请求历史**
；否则计数归零、回收句柄失效、审批依据丢失。该契约需写进 Javadoc，并可在 `HitlAgentResponse` 上补 `toNextRequest()` 之类的便捷方法。

Gap：`truncateOrCompressMessageList` 在审批判定之前执行，`approval` 退出时其副作用（循环内的 `req`）被丢弃 →
下一轮会重算一次，结果正确但有重复开销；若后续引入 `summary_done`，需要把总结后的消息回写到 `resp.messageList`。

### 4.4 两种交互模式共用内核

| 模式  | 驱动方    | 对应现状                                          | 使用的方法                |
|-----|--------|-----------------------------------------------|----------------------|
| 强交互 | 前端逐轮驱动 | `OpenAiOpsController.stream()` + `index.html` | `infer`（每 HTTP 请求一次） |
| 弱交互 | 服务端闭环  | 目前缺失                                          | `generate`           |

---

## 5. 已知技术风险：多模态会丢内容

`UserMessage` / `ToolMessage` 只有 `text` + `transient rawMessage`。

ops 的视觉图片（`OpenAiRichUserMessage`）、附件清单，经 `HitlMessage → AiMessage` 转换后**只剩文本**。

基座若要支持多模态，必须留逃生舱（见 §8 决策 3）。

---

## 6. 实施路线

### M0：内核纠错（单文件，风险最低）—— 进行中

已完成（commit `f7952374`）：

- ✅ `generate` 入口 null 兜底（P0-1）
- ✅ `prefillContextRecycleMap` 修复（P0-3）
- ✅ `maxToolCallCount` 超限直接退出（P1-7）
- ✅ `HitlAgentResponse.runStatus` + `RunStatus` 常量（P0-2 的出口部分）
- 🟡 `onToolCallsApproval` 审批钩子（P0-2 的策略部分）

M0 剩余：

- ⬜ 工具结果按 index 槽位顺序回填（P0-4）
- ⬜ `onToolCallsApproval`：`toolManager` 判空、未匹配工具 fail-closed、Map 索引（P0-2 收尾）
- ⬜ `infer` 直调路径同样收紧"审批不全即不执行"（P1-12）
- ⬜ 修正 `RunStatus.interrupted` 大小写，补 `error` 使用点
- ⬜ 验证：`HitlAgentTest` + 假 `AiModel` + 假 `ToolManager`，覆盖空 ctx、全拒绝、并行顺序、超额、回收句柄回查

### M1：解耦扩展点（让 infer 具备替换 controller 的能力）

- 抽出 `HitlEventListener` / `HitlToolResultProcessor` / `HitlPromptInjector` / `HitlApprovalPolicy` / `AiStreamModel`
  （新增接口，不动 `AiModel`）
- ops 侧实现 `HitlOpenAiAdapter` + `OpsHitlEventListener`
- **只做影子对比**：同一请求走老路径与新路径，比对 `completion` 报文（复用现成的 `ECHO_REQUEST_PAYLOAD` 输出）是否等价

### M2：会话与单飞（弱交互闭环）

- `HitlSession` + `HitlInterjectQueue` + 每 session 串行锁，落地 `generate`
- 补齐前端 `drainSessionContinues` 与后端 `isInterjectSafeBoundary` 的服务端等价物

### M3：ops 接入（双轨灰度）

- 配置 `i2f.springboot.ops.open-ai.engine=legacy|hitl`，`/stream` 内部二分
- `generate` 模式先服务新场景（后台任务、MCP 直连），不碰运维页入口，避免回归现有插话/总结/授权链路

### M4：收敛

- 老路径下线、controller 瘦身
- 前端若切到 `generate`，`_sessionRuntimeMap` 中的
  `pendingContinues / drainTimer / pendingInterjectEcho / interjectRetry*` 整套可删（约 300 行的净收益）

---

## 7. 回归不变式（迁到服务端后必须逐条守住）

1. `assistant(tool_calls)` 后必须紧跟**同序**的 tool 消息，中间不得插入任何插话/系统消息。
2. 插话只在"工具结果已补齐"的安全边界插入，且**先回显后转换**（`convertOpenAiUserMessage` 会改写 `user.content`）。
3. `summary-history` 轮独占：该轮及其工具续跑轮都不投递插话。
4. 同一 session 任意时刻只有一个 `infer` / `generate` 在跑（单飞）。
5. 本轮结束未回显的插话必须退回队首并限次重试，不能静默丢弃。
6. 系统消息注入使用 `add(0, ...)`，后插入的排在更前面 —— 需利用好 KvCache，相对稳定的内容应排在更前面。
7. 传回前端的对象不应挂自定义字段（`OpenAiMessageVo` 反序列化对未知属性可能严格失败），重试计数等运行时状态只能留在后端。

---

## 8. 待拍板的三个决策（含推荐）

### 决策 1：状态归属

- 选项 A：服务端有状态会话
- 选项 B：客户端往返（像 `recycleMap` 那样把 ctx 快照给前端）

**推荐**：内核双支持；ops 先走往返（前端历史本来就在客户端），`generate` 场景才用服务端会话。

### 决策 2：流式

- 选项 A：扩展 `AiModel` 增加流式方法
- 选项 B：基座不动，ops 适配层自己做回调

**推荐**：**新增** `AiStreamModel extends AiModel`，基座只做 `instanceof` 可选探测，不动现有实现，零回归。

### 决策 3：多模态

- 选项 A：给 `HitlMessage` 加 `Object raw` 逃生舱
- 选项 B：升级 `UserMessage` 支持 content parts

**推荐**：先加逃生舱（约 1 天工作量，零回归），M4 再评估升级 `UserMessage`；否则视觉、附件两条链路在基座里必然丢内容。

---

## 9. 下一步动作（M0 剩余）

仍只动 `HitlAgent` 一个文件，按风险从低到高：

1. `onToolCallsApproval`：补 `toolManager == null` 判空；未匹配到工具定义时返回 `true`（fail-closed）；用
   `Map<String, ToolDefinition>` 替代双重循环
2. 修正 `RunStatus.interrupted` 字面量为 `interrupted`，并在 `generate` 外层 `catch` 中设置 `error`
3. 工具结果按 call index 预分配 `ToolMessage[]` 槽位，`latch.await` 后按序追加（P0-4）
4. `infer` 直调路径收紧审批前置判定（P1-12）
5. 补 `HitlAgentTest`（假 `AiModel` + 假 `ToolManager`）：空 ctx、全拒绝、并行顺序、超额、回收句柄回查、`approval` → 恢复 的完整回合

完成后回填 §2.1 看板与 §1.4 变更记录。
