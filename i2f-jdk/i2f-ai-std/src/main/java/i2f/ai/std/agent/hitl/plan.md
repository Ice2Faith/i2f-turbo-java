# HitlAgent 通用 Harness 基座 —— 分析与实施计划

> 状态：**待评审，尚未改动任何代码**
> 范围：`i2f-ai-std` 的 `i2f.ai.std.agent.hitl` 内核 + `i2f-springboot-ops-starter` 的 open-ai 适配层
> 目标：把 `OpenAiOpsController` + `assets/ops/open-ai/index.html` 中的通用逻辑下沉为可复用的 HITL Harness 基座

---

## 0. 一句话结论

`HitlAgent.infer()` 的骨架方向是对的（"延迟一轮执行 tool_calls"天然构成授权窗口），但 `generate()` 的 HITL 分支还是
TODO，且内核缺少**可观测出口、会话运行态、审批策略**三块，无法直接承接 ops 的强交互链路。建议先修 6
个确定性缺陷（M0，单文件），再按扩展点逐步解耦，最后双轨灰度替换。

---

## 1. 现状判定

### 1.1 已有能力

| 部分                   | 已实现                                                                                                                                     | 评价                                  |
|----------------------|-----------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------|
| `HitlAgent.infer`    | 消息/工具/技能/主动 RAG 注入，`ToolCallContextHolder` 桥接，上一轮 `tool_calls` 执行，审批 + 外部预执行结果，并行工具池，ToolMessage/Arguments 回收                           | 骨架可用，语义正确                           |
| `HitlAgent.generate` | 轮次计数、截断/总结钩子、配对修复                                                                                                                       | **半成品**，关键分支是 TODO                  |
| 支撑类                  | `HitlRequest` / `HitlMessage` / `HitlAgentContext` / `HitlAgentResponse` / `tool.HitlToolCallApproval` / `tool.HitlToolPreCalledResult` | 结构与 ops 的 `OpenAiMessageVo` 对齐，方向正确 |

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

## 2. 必须优先修复的缺陷

### P0（阻塞基座，M0 修）

1. **`generate()` 对 `_ctx == null` 直接 NPE**
   `infer()` 有 null 兜底，`generate()` 在 `while (ctx.getMaxInferCount() ...)` 处就解引用。
   → 入口统一 `HitlAgentContext ctx = _ctx == null ? new HitlAgentContext() : _ctx;`

2. **HITL 语义在 `generate()` 中被架空**
   `L210-L214` 的 TODO 实际效果是"塞一个空审批表 → 全部放行"，弱交互模式等于零审批。
   缺两样东西：**审批策略钩子** + **可暂停返回的出口（status）**。

3. **`prefillContextRecycleMap` 自我覆盖**
   `L466-L484`：先用空 map 覆盖 `ctx.recycleMap`，再从"这个空 map"往外拷贝。
   → 每轮回收引用全部丢失，`ref://` 句柄无法回查，回收机制形同失效。

4. **并行工具结果顺序不确定**
   `L598-L606`：并发任务直接 `add` 到消息列表，tool 消息顺序 = 任务完成顺序。
   → 严格实现的 provider 要求 tool 消息与 `tool_calls` 同序。应改为按 call index 预分配槽位后顺序回填。

5. **没有任何可观测出口**
   无事件/监听器；`AiModel` 只有阻塞式 `generate(AiRequest)`。
   → ops 的 SSE 打字机、`echo_progress`、`echo_tool` 全部无法复用，基座接不进 UI。

6. **没有会话/运行态载体**
   单飞锁、插话队列、待审批集合、总结归档，目前全在前端 `_sessionRuntimeMap` 里。
   `HitlAgentContext` 只有计数与开关，缺"运行态"。
   → 没有它，`安全边界投递插话` 与 `暂停-恢复` 都无法实现。

### P1（M1 处理）

7. `maxToolCallCount` 超限后只拒不放 → 空转到 `maxInferCount`，浪费 token。应直接返回 `LIMIT_REACHED`。
8. 工具返回的 `TmpFileTools.FileAttachMessage` / `AsyncTaskMessage` 是 ops 专有副作用类型，硬编码进基座会绑死模块依赖 → 抽
   `HitlToolResultProcessor`。
9. `trimHeadUnpairedToolCalls` / `removeEffectHeadMessage` 对非 `stdTypes`（如 `summary`）消息的边界计算不安全，存在误删整段的可能，需补测试确认。
10. 回收协议 `ref://` 缺内置的 `ref_content` 工具（目前靠 ops 的 `RecycleTools` 提供）→ 基座应自带或强制校验存在。
11. 主动 RAG 结果以 `UserMessage` 追加到消息末尾，会改变"最后一条用户消息"的位置，影响总结/截断的边界判定 → 建议改为
    `SystemMessage` 前置或独立标记。
12. 审批缺失时当前实现会"跳过未审批项继续推理"，应收紧为"一个工具都不执行，直接返回 `WAITING_APPROVAL`"。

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

### 4.1 状态枚举

```java
enum HitlRunStatus {
    DONE,              // 末条 assistant 无 tool_calls，正常结束
    WAITING_APPROVAL,  // 存在未决审批：本轮不推理、不插话，直接返回
    SUMMARY_DONE,      // 总结轮完成，外部据此归档并裁剪历史
    LIMIT_REACHED,     // 推理/工具次数撞线，需显式放行才能继续
    INTERRUPTED,
    ERROR
}
```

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

### 4.3 `generate`（循环 / 有状态）

```
持有 HitlSession
loop {
    limitCheck                       → LIMIT_REACHED / INTERRUPTED
    resp = infer(session.snapshotRequest(), session.ctx, listener)
    resp.status == WAITING_APPROVAL  → return（外部收集授权后再次 generate）
    resp.status == DONE              → return
    有 tool_calls:
        策略 == 全自动            → 下一轮
        策略 == 需授权且存在需授权项 → return WAITING_APPROVAL（回填待审批列表）
    截断 / 总结（仅在"工具结果已补齐且无待审批"的边界执行）
    插话（每轮开始前消费队列头一条）
}
```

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

### M0：内核纠错（单文件，风险最低）

- 修 P0-1 / P0-3 / P0-4
- `infer` 收紧"审批不全即不执行"
- 补 `HitlRunStatus`，`HitlAgentResponse` 增加 `status` 字段
- 验证：`HitlAgentTest` + 假 `AiModel` + 假 `ToolManager`，覆盖空 ctx、全拒绝、并行顺序、超额、回收句柄回查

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

## 9. 建议的启动动作

从 **M0** 开始，只动 `HitlAgent` 一个文件：

1. `generate` 入口 null 兜底
2. `prefillContextRecycleMap` 修复
3. 工具结果按 index 槽位顺序回填
4. 审批不全 → 不执行任何工具，返回 `WAITING_APPROVAL`
5. `HitlAgentResponse` 增加 `status`
6. 补 `HitlAgentTest`

风险最低，且顺手把三个确定性 bug 清掉。
