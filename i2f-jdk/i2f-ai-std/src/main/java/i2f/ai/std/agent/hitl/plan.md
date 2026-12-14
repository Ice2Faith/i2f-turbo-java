# HitlAgent 通用 Harness 基座 —— 现状与实施计划

> 状态：**M0 内核能力成型**（快照 HEAD `836a4be82`，`feat(ai): dynamic recommmend tools/skills`）。
> 已具备：ReAct 循环、工具审批策略、结构化输出、LRU 动态工具加载、技能 / 工具语义推荐、
> 历史截断与总结、工具结果回收（`ref://`）。
> 范围：`i2f-ai-std` 的 `i2f.ai.std.agent.hitl` 包（含 `tool` / `tools` 子包）；ops 适配层未动工。
> 目标：把 `OpenAiOpsController` + `assets/ops/open-ai/index.html` 中的通用逻辑下沉为可复用 HITL Harness 基座。

---

## 0. 一句话结论

内核主干已可用，并已长出三个扩展点（审批策略、动态工具、结构化输出）：
`prepare → next*` 驱动、`infer` 延迟一轮执行 `tool_calls`、审批 / 限额 / 总结 / 截断 / 结构化都有对外出口（`RunStatus`）。

剩余工作分两类：

1. **内核缺陷收口**：并行结果顺序（P0-4）、头部配对裁剪 off-by-one（P1-9）、主动 RAG 注入位置（P1-11）、
   技能推荐判空（P1-14）、恢复契约 Javadoc 与 `error` 出口（P1-13）、单测。
2. **接入能力**：事件 / 流式出口（P0-5）、会话运行态（单飞 + 插话队列，P0-6）。

ops 适配层（事件实现、SSE、双轨灰度）仍属 M2 之后，当前只有内核 + demo。

---

## 1. 已落地能力

| 组件 / 方法                                                 | 能力                                                                                                                                                                                  |
|---------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `HitlAgent.prepare(request, ctx)`                       | 建立 `HitlAgentResponse`（`messageList=request.messageList`、`ctx` 为 `null` 时新建、空 `toolList`、`runStatus=finish`），不触发推理                                                                  |
| `HitlAgent.next(resp, append)`                          | `generate(resp.messageList + append.messageList, resp.context)`；`append` 为 `null` / 空即"继续跑"，强交互与恢复的唯一入口                                                                             |
| `HitlAgent.generate(request, ctx)`                      | 循环编排，六个对外出口：`interrupted` / `limited`(推理上限) / `limited`(工具上限) / `summary_done` / `approval` / `finish`；截断与结构化续跑为内部 `continue`                                                       |
| `HitlAgent.infer(request, ctx)`                         | 单轮流水线（见 §1.2）：消息转换 → 技能注入 / 推荐 → 工具装载 / LRU 裁剪 / 推荐 → 主动 RAG → 执行上一轮 `tool_calls` → 回收 → system 合并置顶 → 模型推理 → 返回全量快照                                                                |
| `handleStructureResult` / `makeStructureResultTool`     | 结构化输出：按 `structureResultType` 动态生成 `result_store_<uuid>` 临时工具；判定完成但未取到结果时注入指令并自我续跑                                                                                                  |
| `onToolCallsApproval` / `getToolCallApprovalStrategy`   | 审批判定：`Map<String, ToolDefinition>` 索引 + `HitlToolCallApprovalStrategy`，为每个调用预置审批条目                                                                                                  |
| `filterTools` / `recommendTools`                        | LRU 工具裁剪与语义推荐（embedding 相似度），并固定保留框架工具                                                                                                                                              |
| `recommendSkills`                                       | 技能语义推荐（embedding 相似度），生成"# 技能推荐" system 消息                                                                                                                                          |
| `truncateOrCompressMessageList`                         | 历史超 `maxHistoryCount` 时：总结模式插入 `summary` 轮，截断模式保留首 system / 首 user / 末 user                                                                                                         |
| `resolvedSummaryResult`                                 | 总结轮装配：`system + first user + last user + "summary all." + last assistant + "continue"`                                                                                              |
| `callTools`                                             | 执行历史末条 `assistant(tool_calls)`：幂等跳过 / 审批 / 外部预执行 / 结构化工具 / 内部 `toolManager` / 并行池 / 超时占位 / 顺序回填                                                                                     |
| `recycleToolMessage`                                    | 旧 `ToolMessage` 内容与 `tool_calls` 参数超阈值时回收为 `ref://` 引用                                                                                                                              |
| `HitlAgent` 可注入组件                                       | `model` / `toolManager` / `ragWorker` / `skillsTools` / `jsonSerializer` / `toolPool` / `embeddingCache`（`@Data` + `BaseMutator`，链式赋值）                                              |
| `HitlAgentContext`                                      | 开关与计数：tools / parallel / alignOrder / mergeTopSystemMessage / skills / rag / truncate / summary / recycle / LRU / 结构化 / 超时秒数 / 限额 / 审批表 / 预执行表 / `recycleMap` / `custom`（默认值见 §1.4） |
| `HitlAgentResponse`                                     | `messageList` + `toolList` + `context` + `runStatus`；`last()`、`structureResult()` 快捷方法；`RunStatus` 6 个常量                                                                            |
| `HitlMessage` / `HitlRequest`                           | user / assistant / system / tool 四种标准类型 + 扩展类型 `summary`（`fromSummary` 生成总结指令）；`HitlRequest` 提供 `system()` / `user()` / `add()` 快捷构造                                                |
| `HitlStructureResult`                                   | `data` / `success` / `message`，结构化输出的一次性结果载体                                                                                                                                        |
| `tool.HitlToolCallApprovalStrategy`                     | 审批策略接口 `needApproval(call, def, ctx)`；内置 `AnyTagAllow…`（默认，`auto` tag 放行）与 `FullAccess…`（全放行）                                                                                       |
| `tool.HitlToolCallApproval` / `HitlToolPreCalledResult` | 审批条目（id + 拒绝标记 + 拒绝原因）、外部预执行结果                                                                                                                                                      |
| `tools.RecycleTools`                                    | 基座内置回收协议：`ref://` 常量、`recycleArguments` 递归回收（`CharSequence` / `Map` / `List` / 数组）、`ref_content` 回查工具                                                                               |
| `tools.DynamicToolLoaderTools`                          | 基座内置动态工具清单：`tools_provider_list` / `list_tools_from_providers` / `search_tools` / `load_tools_by_names` + `SYSTEM_PROMPT`                                                           |
| `tools.RagEmbeddingCache`                               | embedding LRU（8192）+ 本地文件缓存（30s 落盘），供技能 / 工具推荐复用                                                                                                                                    |

工具执行：`toolManager`（`support` 校验 + `callTool`）+ `ToolCallContextHolder` 线程上下文；并行池为
`createPool(cpu*2+2, cpu*4+2, 512)` 的 `ThreadPoolExecutor`（`CallerRunsPolicy`）；
`latch.await(ctx.toolCallMaxWaitTimeoutSeconds)`（默认 300s）兜底，超时未回收的调用补 `[warn] tool execute timeout!`
占位以保证 `tool_calls` / `tool` 配对；`enableAlignToolCallResultOrder`（默认 `false`）决定是否按 `tool_calls` 顺序回填；
工具结果非 `CharSequence` 一律 `jsonSerializer` 序列化——基座内不含任何 ops 专有类型。

### 1.1 不可"优化"的契约（改动前必读）

1. `infer` 执行的是**历史末条 `assistant(tool_calls)` 中记录的工具调用**，不是本轮模型输出的 `tool_calls`。
   授权窗口天然存在于两次 `infer` 之间；改成"拿到本轮 `tool_calls` 就地执行"= HITL 语义消失。
2. **已执行的调用幂等跳过**：`callTools` 从尾部向前连续扫描 `tool` 消息收集 id，遇 `assistant` 或任意其他类型即停；命中 id
   直接跳过。
   总结轮续跑、审批后续跑都依赖这一点。
3. 运行状态全部挂在 `HitlAgentResponse` 上（`messageList` + `context`，含计数、`recycleMap`、审批表、`lruToolNames`、
   `structureResult`）。
   外部再次进入必须回传上一次的 `resp`，不能拿原始历史重来，否则计数归零、`ref://` 句柄失效、审批依据丢失。
4. 审批表 / 预执行表只活一轮：`infer` 结束时把 `ctx.toolCallApprovalList` 与 `ctx.toolPreCalledResultList` 置 `null`，
   只保留计数、`recycleMap`、`lruToolNames`。`approval` 出口时审批表已为每个调用预置条目（`reject = needApproval`），
   外部只需**登记拒绝**（或把批准项移除 / 置 `reject=false`），拒绝项保留 `reject=true` 并写 `rejectReason`。
5. 审批策略 fail-closed：`def == null`（未注册或 `toolManager` 为空）或工具无 tag → 需要审批。
   因此"工具集里有的工具"是审批被判定的前提，`toolManager` 必须能列出即将被调用的工具。
6. 提前回收、LRU、结构化依赖外部注册内置工具：开了 `enableRecycleToolMessage/Argument` 应把 `RecycleTools` 注册进
   `ToolManager`（否则 `ref://` 不可回查）；开了 `enableLruTools` 应注册 `DynamicToolLoaderTools`（否则
   `SYSTEM_PROMPT` 提到的 4 个工具并不存在）。基座只提供实现类，不主动装载、也不校验存在性。

### 1.2 单轮流水线与注入顺序

`infer` 实际顺序（序号即执行序）：

```
1)  ctx 兜底 + recycleMap 归一化（重建为 ConcurrentHashMap，过滤 null）
2)  注入 ToolCallContextHolder：request / ctx / modelReq / resp
3)  消息转换（HitlMessage → AiMessage，跳过 toAiMessage() 为 null 的项）
4)  技能：enableSkills && enableTools && skillsTools != null 时
      a. recommendSkills()：embedding 相似度取前 skillRecommendCount 条 → "# 技能推荐" SystemMessage add(0, ...)
      b. 技能清单：SkillsHelper.convertSkillDefinitionsAsSystemPrompt() → SystemMessage add(0, ...)
5)  工具：enableTools 时 listTools() → filterTools()（LRU 保留 / 推荐 / 淘汰 + 框架固定工具）
      → enableLruTools 时 DynamicToolLoaderTools.SYSTEM_PROMPT add(0, ...)
6)  主动 RAG：enableRags && enablePositiveRag && ragWorker != null 时，取最后一条 std 消息做 rag_search，
      结果序列化后以 UserMessage 追加到 modelReq 末尾（缺陷 P1-11）
7)  callTools()：执行上一轮 tool_calls（审批 / 外部预执行 / 结构化工具 / 内部执行 / 并行 / 超时占位 / 回填）
8)  recycleToolMessage()：旧工具结果与参数回收为 ref://
9)  mergeTopSystemMessage()：enableMergeTopSystemMessage 时全部 SystemMessage 合并为一条置顶（包裹 <system_scope>）
10) ret.toolList ← modelReq.toolList 快照（不含结构化临时工具）
11) 结构化：ctx.structureResultTool != null 时追加到 modelReq.toolList
12) model.generate(modelReq) → assistant 追加进 ret.messageList
13) 清空 approvalList / preCalledResultList，保留计数、recycleMap、lruToolNames、structureResult
```

因为技能清单、技能推荐、LRU 提示都是 `add(0, ...)`，**最终 system 置顶顺序为**：
`DynamicToolLoaderTools.SYSTEM_PROMPT` → 技能清单 → 技能推荐。稳定内容应尽量前置以命中 KvCache（见 §7.6）。

### 1.3 独立工程验证（已通过）

`test/TestAgent.java.demo`（`.demo` 后缀，不参与编译）在独立 Maven 工程中手工跑通：

- 驱动方式仅两行：`prepare(...)` + 循环 `next(resp, append)`，与未来 ops 适配层的调用方式一致
- 模型：`HttpOpenAiAiModel`（`DASHSCOPE_OPENAI_URL` + `deepseek-v4.1-flash-1017`）阻塞式 `generate`，无流式
- 技能：`SkillsHelper.scanFileSystemSkills()` → system 注入，并开启技能语义推荐
- RAG：`HttpOpenAiRagEmbeddingModel`（`qwen3.7-text-embedding-flash`）+ `InMemoryRagEmbeddingStore` /
  `InMemoryRagDocumentsStore`，并注册 `RagTools`
- 工具：`ContextAppToolManager` + `JsonSchemaAnnotationResolver` 注册 `LocalFileTools` / `CommandTools` /
  `RecycleTools` / `DatetimeTools` / `RagTools`（工具来自 ops 包，但通过 `ToolManager` 注入，基座零依赖）
- 审批：`approval` 状态 → 预置表中 `reject=false` 的自动通过项跳过，其余逐条 `Radio`（批准 / 拒绝）→
  清空审批表后只把拒绝项写回 `HitlToolCallApproval(reject=true, reason)` → `next` 继续
- 总结：`summary_done` 状态 → 打印压缩结果 → `next` 续跑（覆盖 `resolvedSummaryResult` 的裁剪与 `continue` 指令）
- 结构化输出：`runStructureResult()` 场景（`enableStructureResult + structureResultType=DateVo` +
  `FullAccessHitlToolCallApprovalStrategy`）循环 `next` 直到 `finish`，再从 `resp.structureResult()` 取回
  `HitlStructureResult`

未覆盖：流式打字机、事件回显、插话队列、会话单飞、真并发下的结果顺序、异常路径（`RunStatus.error`）、
LRU 淘汰与工具推荐的量化效果。

### 1.4 关键配置（`HitlAgentContext` 默认值）

| 分组     | 字段                                                                                                              | 默认                                                |
|--------|-----------------------------------------------------------------------------------------------------------------|---------------------------------------------------|
| 工具     | `enableTools` / `enableParallelToolCalls` / `toolCallMaxWaitTimeoutSeconds` / `enableAlignToolCallResultOrder`  | `true` / `true` / `300` / `false`                 |
| 审批     | `toolCallApprovalStrategy` / `toolCallApprovalList` / `toolPreCalledResultList`                                 | `null`→`AnyTagAllow(auto)` / `null` / `null`      |
| 回收     | `enableRecycleToolMessage`(+`LastKeepCount=20`,`MinLength=512`) / `enableRecycleToolArgument`(同) / `recycleMap` | `true` / `true` / `null`→`ConcurrentHashMap`      |
| LRU 工具 | `enableLruTools` / `maxLruToolsCount` / `enableLruToolRecommend` / `lruToolRecommendCount` / `lruToolNames`     | `true` / `20` / `true` / `5` / `null`→`ArrayList` |
| 技能     | `enableSkills` / `enableSkillRecommend` / `skillRecommendCount`                                                 | `true` / `true` / `5`                             |
| RAG    | `enableRags` / `enablePositiveRag` / `positiveRagCount`                                                         | `true` / `false` / `3`                            |
| 历史     | `enableTruncateHistory` / `maxHistoryCount` / `enableSummaryHistory`                                            | `true` / `30` / `true`                            |
| 限额     | `maxInferCount` / `currentInferCount` / `maxToolCallCount` / `currentToolCallCount`                             | `300` / `0` / `300` / `0`                         |
| 结构化输出  | `enableStructureResult` / `structureResultType` / `structureResultTool` / `structureResult`                     | `false` / `null` / `null` / `null`                |
| 其他     | `enableMergeTopSystemMessage` / `custom`                                                                        | `false` / `null`                                  |

注意：技能注入要求 `enableTools` 同时为真（技能靠工具读取文档 / 资源）；`enableRags` 只影响主动 RAG 与 `RagTools`
固定保留，`ragWorker` 为 `null` 时相关能力静默关闭（技能推荐例外，见 P1-14）。

---

## 2. 缺陷与进度看板

### 2.1 看板

| 编号    | 缺陷                                            | 状态                                                                                     |
|-------|-----------------------------------------------|----------------------------------------------------------------------------------------|
| P0-4  | 并行工具结果顺序不确定                                   | 🟡 `enableAlignToolCallResultOrder=true` 时按调用序回填；默认 `false` 时按 `ConcurrentHashMap` 迭代序 |
| P0-5  | 无可观测出口（事件 / 流式）                               | ⬜ 未处理                                                                                  |
| P0-6  | 无会话 / 运行态载体                                   | 🟡 `prepare`/`next` 给出外部驱动契约；无单飞锁、插话队列、待审批集合                                           |
| P1-9  | 头部配对裁剪 off-by-one / 误删非 std 消息                | ⬜ 未处理                                                                                  |
| P1-11 | 主动 RAG 注入位置与检索消息选取不一致                         | ⬜ 未处理                                                                                  |
| P1-12 | 审批不全即执行（`infer` 直调路径）                         | 🟡 强交互已改由 `next → generate` 覆盖，直调 `infer` 不再推荐，但仍未收紧                                   |
| P1-13 | 恢复契约未 Javadoc 化、`RunStatus.error` 未使用         | 🟡 入口已提供，文档与异常出口待补                                                                     |
| P1-14 | `recommendSkills` 未判空 `ragWorker` → NPE       | ⬜ 未处理                                                                                  |
| P2-1  | LRU 裁剪 O(n²) 线性判定 + 固定工具靠名称后缀匹配               | ⬜ 未处理                                                                                  |
| P2-2  | 结构化 / LRU / 推荐无单测；两处"重建 resp"保留瞬时 `runStatus` | ⬜ 未处理                                                                                  |
| P2-3  | `embeddingCache` 字段级启动 daemon 线程 + 30s 全量落盘   | ⬜ 未处理                                                                                  |

已关闭：P0-1（`generate` 的 `ctx` null 兜底）、P0-2（审批索引化 + 未匹配工具 fail-closed + 策略接口化）、
P0-3（`prefillContextRecycleMap` 自我覆盖）、P0-7（截断分支 `continue` 绕过审批 —— 审批判定已前移到 `continue` 之前）、
P1-7（`maxToolCallCount` 超限空转）、P1-8（ops 副作用类型硬编码）、P1-10（基座自带 `RecycleTools` 与 `ref_content`）、
`RunStatus.interrupted` 大小写、`summary_done` 缺失、审批未匹配工具 fail-open、总结轮 `tool_calls` 与 tool 消息配对剥离。

### 2.2 未关闭项详情

1. **P0-4 结果顺序**：`callTools` 的 `else` 分支直接遍历 `passedToolCallIdMap`（`ConcurrentHashMap`）追加，
   既非完成序也非调用序；开关打开时先移除已提前进入历史的同 id `tool` 消息，再按 `tool_calls` 顺序重填。
   → 严格要求的 provider 必须显式打开开关（或把默认值改为 `true`）。
2. **P0-5 可观测出口**：无事件 / 监听器；`AiModel` 只有阻塞式 `generate(AiRequest)`，类型层无流式方法。
   `HttpOpenAiModelStreamApi`（`i2f-ai-rest-openai`）已提供 SSE chunk 迭代器，可作为 M1 流式实现的搬运素材，
   但类型层仍缺 `AiStreamModel`。ops 的 SSE 打字机、`echo_progress`、`echo_tool` 全部无法复用。
3. **P0-6 会话运行态**：单飞锁、插话队列、待审批集合、总结归档仍无载体；`HitlAgentContext` 只有开关、计数与
   `lruToolNames` / `recycleMap` / `structureResult` 等运行数据。没有它，"安全边界投递插话"与"暂停-恢复"都无法落地。
4. **P1-9 边界裁剪**：`trimHeadUnpairedToolCalls` 的删除循环 `for (i = 0; i < trimHeadIdx; i++)` 少删一条
   （`trimHeadIdx` 是下标，需要删到 `trimHeadIdx + 1`），头部会残留未配对的 `tool` 消息；且 `trimHeadIdx` 在
   非 std 消息（`summary`）上同样推进，头部 `summary` 会被一并删掉。需补单测锁定行为。
5. **P1-11 主动 RAG**：检索结果以 `UserMessage` 追加在本次 `modelReq` 末尾（不进入 `ret.messageList`），模型看到的
   "最后一条消息"变成检索结果而非用户指令 → 建议改为前置 `SystemMessage`；同时检索选的是"最后一条 std 消息"
   （可能是 tool / assistant），与 `recommendSkills` / `recommendTools` 的"仅最后一条消息为 user 才推荐"不一致，
   建议统一为 user 判定。
6. **P1-12 审批门位置**：`callTools` 中审批表为空即视为全部批准，直调 `infer` 时"审批不全"会直接执行；
   `generate` 已用 `onToolCallsApproval` 出口覆盖。契约上应显式声明"`infer` 不承担审批门"。
7. **P1-13 恢复契约**：`prepare` / `next` 语义、`resp` 必须回传的要求尚未写进 Javadoc；`RunStatus.error` 已定义但
   无使用点（`generate` 无 `try/catch`，异常仍直接抛给调用方）。
8. **P1-14 技能推荐判空**：`recommendSkills` 直接调用 `ragWorker.getModel()`，`ragWorker == null` 时 NPE
   （`recommendTools` 有判空）；而入口条件 `enableSkills && enableTools && skillsTools != null` 并不要求 `ragWorker`。
9. **P2-1 LRU 裁剪成本**：`filterTools` 每轮 `toolManager.listTools()` 全量取回，并用 `LinkedList.contains` 线性判定，
   工具量大时 O(n²)；固定框架工具用 `name.endsWith(...)` 识别，存在后缀同名误判风险。
10. **P2-2 测试与瞬态**：无 `HitlAgentTest`；`generate` 的截断分支与结构化续跑分支都以 `resp.getRunStatus()`
    （来自 `infer`，恒为 `null`）重建响应，属内部瞬时态，需在收口时统一。
11. **P2-3 embedding 缓存生命周期**：`HitlAgent` 字段初始化即 `new RagEmbeddingCache("dynamic-recommend").run()`，
    每个实例一个 daemon 线程、每 30s 全量序列化写 `RUNTIME_TMP_DIR/embedding-cache/dynamic-recommend.json`；
    多实例共享同一文件路径。应改为可注入 / 单例。

---

## 3. 目标架构：三层职责切分

### 3.1 基座（`i2f-ai-std`，零 ops 依赖）

```
i2f.ai.std.agent.hitl
├─ HitlAgent                        ✅ 单轮流水线(infer) + 循环编排(generate) + 外部驱动(prepare/next) + 结构化输出
├─ HitlAgentContext/Response        ✅ 开关、计数、运行数据；RunStatus 常量
├─ HitlMessage/HitlRequest          ✅ 四种标准类型 + summary 扩展类型
├─ HitlStructureResult              ✅ 结构化输出结果载体
├─ tool/                            ✅ 审批策略接口 + AnyTagAllow / FullAccess 实现 + 审批表/预执行表
├─ tools/                           ✅ RecycleTools、DynamicToolLoaderTools、RagEmbeddingCache
├─ test/                            ✅ TestAgent.java.demo（不参与编译）、DateVo（结构化输出示例类型）
├─ HitlSession                      ⬜ messages + ctx + 插话队列 + 待审批 + 运行态
├─ event/HitlEventListener          ⬜ onProgress / onDelta / onToolCall / onToolResult
│                                   ⬜ / onUsage / onInterject / onApprovalRequired
├─ interject/HitlInterjectQueue     ⬜ 队首 peek/take + 安全边界判定
├─ prompt/HitlPromptInjector        🟡 技能清单/技能推荐/LRU 提示/主动 RAG 仍内联在 infer，需抽接口
├─ stream/AiStreamModel             ⬜ 新增 extends AiModel，基座只做 instanceof 探测
└─ codec/HitlContextCodec           ⬜ ctx 序列化往返（无状态强交互模式）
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

适配层需要使用基座内置工具时，把 `RecycleTools` / `DynamicToolLoaderTools` 与 ops 工具一起注册进 `ToolManager`
（基座只提供实现类，不主动装载）。

### 3.3 切分原则

> **凡是在 `OpsOpenAiConsts` 里出现过 `ECHO_*` 名字的，都是适配层的事。**

基座只认识 `onEcho(String type, Object payload)`，这样可零依赖复用于：后端定时任务、MCP 服务、A2A Agent、CLI 等弱交互场景。

参考规模（下沉收益量级）：`OpenAiOpsController.stream()` 约 1.1k 行，`index.html` 的 ReAct 循环 + 单飞调度 + 插话队列约
900 行。

---

## 4. 对外契约

### 4.1 `RunStatus`（`HitlAgentResponse.RunStatus`，`String` 常量）

| 常量             | 语义                               | 现状                 |
|----------------|----------------------------------|--------------------|
| `finish`       | 末条 assistant 无 `tool_calls`，正常结束 | ✅                  |
| `approval`     | 存在未决审批，本轮退出；外部回填拒绝项后 `next`      | ✅                  |
| `summary_done` | 总结轮完成；外部可打印/归档压缩结果后 `next` 续跑    | ✅（demo 即此模式）       |
| `limited`      | 推理次数或工具次数撞线                      | ✅                  |
| `interrupted`  | 线程被中断                            | ✅                  |
| `error`        | 异常退出                             | ⬜ 已定义未使用（当前异常直接抛出） |

常量命名统一为小写下划线。后续可评估升级为 `enum` + `code`，避免字符串拼写风险。

### 4.2 `prepare` / `next`（外部驱动契约）

```
prepare(request, ctx) → resp{ messageList = request.messageList, ctx, toolList = [], runStatus = finish }

next(resp, append)    → generate(resp.messageList + append.messageList, resp.context)
                        // append 为 null / 空：等价"继续跑"（审批后续跑、总结后续跑、结构化续跑皆如此）
```

契约要点：`resp` 是唯一的状态载体，必须原样回传；`next` 内部重新拷贝消息列表，外部持有的 `resp` 不会被就地篡改。
该语义待写入 Javadoc（P1-13）。

### 4.3 `infer`（单轮 / 无状态 / 幂等）

实现见 §1.2。明确**不做**的事：截断、总结、循环、插话、审批门。

现状差距：

- 审批不全会逐项跳过并继续推理（P1-12，直调 `infer` 才会遇到）
- 安全边界插话**未实现**（P0-5 / P0-6 依赖）
- 返回的是**全量快照**（`request.messageList + 本轮新增`），不是 delta；`runStatus` 不由 `infer` 设置
- `ret.toolList` 是"本轮暴露给模型的工具"快照，不含结构化临时工具（可从 `ctx.getStructureResultTool()` 取）

### 4.4 `generate`（循环 / 有状态）

```
init resp{ messageList = request.messageList, ctx, toolList = [], runStatus = finish }
loop {
    Thread.isInterrupted()                  → interrupted → break
    currentInferCount >= maxInferCount      → limited     → break
    currentToolCallCount >= maxToolCallCount→ limited     → break
    currentInferCount++
    resp = infer(req, ctx); req = resp.messageList 拷贝; ctx = resp.context
    currentToolCallCount >= maxToolCallCount→ limited     → break
    msg = resp.last().toAiMessage()
    resolvedSummaryResult(req)              → summary_done → break   // 总结在循环内产生、对外可见
    truncateOrCompressMessageList(req, ctx) → 命中则重建 resp 并记 hasCompressed
    msg 的 tool_calls 需审批（onToolCallsApproval） → approval → break  // 审批判定在截断之后、continue 之前
    hasCompressed                           → continue              // 内部续跑，不对外回传
    msg 为无 tool_calls 的 assistant          → isFinish
    isFinish 且 handleStructureResult 命中    → 重建 resp + continue  // 注入"调用 result_store"指令，自我续跑
    isFinish                                → finish      → break
}
```

待办：初始化逻辑与 `prepare` 重复，可合并；截断分支与结构化分支重建的 `resp.runStatus` 取自 `infer`（未设置，恒为
`null`），仅内部瞬时态，需在收口时统一（P2-2）。

### 4.5 结构化输出契约

```
enableStructureResult + structureResultType
  → makeStructureResultTool 生成 result_store_<uuid>{ data?, success, message? }（tag=auto）
  → infer 把该工具追加进本次 modelReq.toolList（不进入 ret.toolList）
  → callTools 识别该调用并本地执行，回调写入 ctx.structureResult
  → assistant 无 tool_calls 且 structureResult 为 null 时，注入 "please call tool `...` to store final result."
     并继续循环（模型未调用即反复自我纠正，直到 maxInferCount 撞线）
  → 取到结果后正常 finish，外部读 resp.structureResult()
```

类型校验：`ctx.structureResultTool` 的绑定方法首参类型与 `structureResultType` 不一致时重建工具；工具名带随机后缀，
跨会话复用同一 `ctx` 不会命中旧工具。

### 4.6 两种交互模式共用内核

| 模式  | 驱动方    | 使用的方法                     | 现状                 |
|-----|--------|---------------------------|--------------------|
| 强交互 | 前端逐轮驱动 | `prepare` → 循环 `next`     | demo 已验证（无流式、无插话）  |
| 弱交互 | 服务端闭环  | `next`（`append=null` 即续跑） | 内核可达，缺单飞锁与插话队列（M2） |

---

## 5. 已知技术风险：多模态会丢内容

`HitlMessage` 是四种标准消息 + `summary` 的强类型容器，没有 `raw` 逃生舱；`UserMessage` / `ToolMessage` 只有
`text` + `transient rawMessage`（且 `callTools` 构造 `ToolMessage` 时显式把 `rawMessage` 置 `null`）。
ops 的视觉图片（`OpenAiRichUserMessage`）、附件清单，经 `HitlMessage → AiMessage` 转换后**只剩文本**。
基座若要支持多模态必须留逃生舱（见 §8 决策 3）。

---

## 6. 实施路线

### M0：内核能力成型（单文件 `HitlAgent` + `tool` / `tools` 子包）—— 收尾中

已完成：`prepare`/`next`、`summary_done` 出口、审批判定前移到截断之前（P0-7）、未匹配工具 fail-closed、
审批表按调用预置条目 + `Map` 索引化 + `HitlToolCallApprovalStrategy` 策略接口（P0-2）、
工具结果顺序对齐开关与超时秒数配置、超时占位结果（P0-4 部分）、总结轮剥离末条 `tool_calls`、
system 合并置顶、截断"未达上限不处理"早退、`toolManager` 判空、`RunStatus` 命名统一、
基座内置 `RecycleTools`（`ref://` + `ref_content`，P1-10）、`DynamicToolLoaderTools`（LRU 动态工具）、
`RagEmbeddingCache`（推荐用 embedding 缓存）、技能 / 工具语义推荐、结构化输出（`HitlStructureResult`）、
独立工程 demo 跑通（含结构化场景）。

剩余（按风险从低到高）：

- ⬜ `trimHeadUnpairedToolCalls` off-by-one 修正 + 非 std 消息中断（P1-9）
- ⬜ `recommendSkills` 判空 `ragWorker`（P1-14）
- ⬜ 主动 RAG 改为前置 `SystemMessage` + 统一 user 判定（P1-11）
- ⬜ `prepare`/`next` 的 Javadoc 化（P1-13）；`generate` 外层 `catch` 设置 `RunStatus.error`
- ⬜ `generate` 初始化复用 `prepare`；截断 / 结构化分支重建 `resp` 的瞬时 `runStatus` 收口
- ⬜ `RagEmbeddingCache` 可注入化（P2-3）
- ⬜ 单测：`HitlAgentTest` + 假 `AiModel` + 假 `ToolManager`，覆盖空 ctx、全拒绝、并行顺序（开关开/关）、限额、超时占位、
  `ref://` 回查、`approval → 恢复`、`summary_done → 续跑`、结构化续跑、LRU 淘汰

### M1：解耦扩展点（让内核具备替换 controller 的能力）—— 部分完成

- ✅ 审批策略已接口化（`HitlToolCallApprovalStrategy` + 两个内置实现）
- ⬜ 抽出 `HitlEventListener` / `HitlPromptInjector` / `AiStreamModel`（`AiModel` 不动）
- ⬜ ops 侧实现 `HitlOpenAiAdapter` + `OpsHitlEventListener`
- ⬜ **只做影子对比**：同一请求走老路径与新路径，比对 `completion` 报文（复用现成的 `ECHO_REQUEST_PAYLOAD` 输出）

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
   注意：基座默认 `enableAlignToolCallResultOrder=false` 并不保证同序（P0-4），接入前必须打开该开关。
2. 插话只在"工具结果已补齐"的安全边界插入，且**先回显后转换**（`convertOpenAiUserMessage` 会改写 `user.content`）。
3. `summary` 轮独占：该轮及其工具续跑轮都不投递插话。
4. 同一 session 任意时刻只有一个 `infer` / `generate` 在跑（单飞）。
5. 本轮结束未回显的插话必须退回队首并限次重试，不能静默丢弃。
6. 系统消息注入使用 `add(0, ...)`，后插入的排在更前面（实际顺序见 §1.2）—— 需利用好 KvCache，相对稳定的内容应排在更前面。
7. 传回前端的对象不应挂自定义字段（`OpenAiMessageVo` 反序列化对未知属性可能严格失败），重试计数等运行时状态只能留在后端。
8. 请求序列化不得出现空 `tool_calls` 数组（已在 `OpenAiMessageHelper` 归 `null`，禁止回退）。

---

## 8. 待拍板的三个决策（含推荐）

### 决策 1：状态归属

- 选项 A：服务端有状态会话
- 选项 B：客户端往返（像 `recycleMap` / `lruToolNames` 那样把 ctx 快照给前端）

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

仍只动 `hitl` 包内文件：

1. `trimHeadUnpairedToolCalls` 删除边界修正 + 保留头部非 std 消息（P1-9）
2. `recommendSkills` 判空 `ragWorker`，避免未配 embedding 时 NPE（P1-14）
3. 主动 RAG 改为前置 `SystemMessage`，检索条件与技能/工具推荐统一为"最后一条消息是 user"（P1-11）
4. `prepare`/`next` 补 Javadoc（`resp` 必须回传、审批表/预执行表一次性、`infer` 不承担审批门）；
   `generate` 外层 `catch` 设置 `RunStatus.error`（P1-12 / P1-13）
5. `generate` 初始化改为复用 `prepare`；截断 / 结构化分支重建 `resp` 的 `runStatus` 收口（P2-2）
6. `RagEmbeddingCache` 由字段创建改为可注入（P2-3）
7. 补 `HitlAgentTest`（假 `AiModel` + 假 `ToolManager`）：空 ctx、全拒绝、并行顺序（开关开/关）、限额、超时占位、
   `ref://` 回查、`approval → 恢复`、`summary_done → 续跑`、结构化续跑、LRU 淘汰

完成后回填 §1 能力表与 §2.1 看板，并把 demo 已验证/未覆盖清单同步到 §1.3。
