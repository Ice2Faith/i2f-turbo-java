# feature.md —— 基座改造方式 与 openai 包复用改造方式

> 本文档是本次 Agent 模块的核心设计备忘，重点记录两类内容：
> 1. **基座（HitlAgent / HttpOpenAiStreamAiModel / i2f-ai-std / i2f-ai-rest-openai）尚未提供、需要改造或适配的能力及其改造方式
     **；
> 2. **openai 包中可复用能力的复用方式与改造方式**。
>
> 本次实施约束：**不修改基座源码**（`i2f-ai-std`、`i2f-ai-rest-openai` 等），所有缺口在 `i2f.springboot.ops.agent` 适配层绕过/补齐；
> 每一项同时给出「基座原生改造建议」，供后续演进使用。项目背景见 `plan.md`，进度见 `todo.md`。
>
> **基座同步说明**：feature.md 最后提交（`de74eca89`）之后，基座已由用户侧完成一批能力补充与类名统一
> （`SHARED_TOOL_POOL`、`HitlRuntimeContext`（已取代 `HitlModelFactory/modelFactory`）、`session.extensions/cache`、基座工具类统一等），
> agent 侧已按最新基座适配，核对记录见文末「六、基座变更核对记录」。

---

## 一、基座能力现状速览（已核实）

| 组件                                                              | 关键能力                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   | 关键限制                                                                                                                                                                                                                                                                                                                          |
|-----------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `HitlAgent`                                                     | createSession / append / appendMessage / resume / resolveApproval / complete；单飞驱动 `routeLock`；内部 `runGenerateLoop` 自动完成多轮「推理→审批→工具执行→再推理」；运行期依赖收敛到 `runtimeContext`（`HitlRuntimeContext`，默认实现即进程级共享 `SHARED_TOOL_POOL`）；`resolveRuntime(session)` 解析顺序：Session 指定的上下文优先，否则 Agent 自身                                                                                                                                                                                                                                                                                                                                                                    | `assistant`/`toolList` 等为单一实例；按会话切换模型/工具等需通过 `HitlRuntimeContext`（通常在创建 Session 后用 `DelegatingHitlRuntimeContext` 包装 Agent 自身上下文的委托实现并通过 `session.setRuntimeContext` 部分覆盖）；旧字段式 get/set 仅兼容，写入要求 Agent 自身上下文为 `DefaultHitlRuntimeContext`；只在 drive 前由 `prefillToolCallContextHolder` 注入 `request/ctx/modelReq/session` 四个上下文键 |
| `HitlAgentContext`                                              | 开关：mergeTopSystemMessage、tools、parallelToolCalls、timeout、alignOrder、approvalStrategy、extraToolList、maxSingleToolCallCount、maxSingleToolSameArgumentFailureCount、echoRequestPayload、recycleToolMessage/Argument、lruTools/maxLruToolsCount/lruToolRecommend/lruToolRecommendCount、skills/skillRecommend/skillRecommendCount、rags/positiveRag/positiveRagCount、truncateHistory/maxHistoryCount/summaryHistory、maxInferCount/maxToolCallCount、structureResult、custom                                                                                                                                                                                       | 无系统提示注入扩展点；无工具过滤扩展点（按绑定类/标签）；无自定义固定工具集合；审批策略需调用方自设；无图片/多模态配置；模型解析已从控制面移除（原 `modelFactory` 合并到 `HitlRuntimeContext`）                                                                                                                                                                                                           |
| `HitlAgentSession`                                              | sessionId、messageList、historyList、toolList、context、runStatus(running/finish/limited/interrupted/error/approval/summary_done)、errorMessage、pendingMessageList、currentInferCount/currentToolCallCount、lruToolNames、recycleMap、toolCallApprovalList、toolPreCalledResultList、structureResultTool/Result、toolCallCountMap/toolFailureCountMap、activeAction、eventSeq；**extensions（`Map<String,Object>` + `extension(key,value)` 链式方法，参与快照序列化）**；**cache（`transient Map<String,Object>`，仅内存复用、不参与序列化）**；**runtimeContext（`transient HitlRuntimeContext`，不参与序列化，会话级覆盖）**；运行时接线 running/mutex/eventConsumers/pendingMessageActionMap；onEvent/offEvent/fireEvent | 无 cancel 标志；无 usage 汇总字段（usage 在 message.assistant 内）；cache 不持久化（仅请求级内存复用）；runtimeContext 不序列化（恢复会话后回退 Agent 自身上下文）                                                                                                                                                                                                           |
| `HitlRuntimeContext`（`runtime` 包）                               | 运行期依赖统一接口：`resolveModel(session)`、`toolManager()`、`ragWorker()`、`skillsTools()`、`jsonSerializer()`、`toolPool()`、`embeddingCache()`、`resolveEmbeddingCache()`；`DefaultHitlRuntimeContext` 默认实现（`Json2Serializer`、共享 `SHARED_TOOL_POOL`、embeddingCache 懒加载进程级共享单例），`AiToolsAutoConfiguration` 以 `@ConditionalOnMissingBean` 注册默认 Bean（注入现有 ToolManager/RagWorker/SkillsTools）；`DelegatingHitlRuntimeContext(parent)` 委托包装器，`withModel/withModelResolver/withToolManager/withRagWorker/withSkillsTools/withJsonSerializer/withToolPool/withEmbeddingCache` 部分覆盖（支持显式覆盖为 null），实现请求级隔离                                                                     | 默认实现 Bean 为共享单例，不应直接写入请求级依赖（应在 Session 上用委托包装器覆盖）；`DelegatingHitlRuntimeContext.withModelResolver` 返回 null 时回退父上下文；`embeddingCache()` 与 `resolveEmbeddingCache()` 区分原始值/兜底策略                                                                                                                                                  |
| `HitlMessage`                                                   | type user/assistant/system/tool/summary；toAiMessage/fromAiMessage/fromSummary(needContinue)/copy                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       | summary 仅固定提示词；无 summary 专属标识字段（仅 type=summary 的消息 + 结果在 assistant）                                                                                                                                                                                                                                                           |
| `HitlAgentEventType`                                            | ECHO_PROGRESS、ECHO_SYSTEM_INJECT、ECHO_SKILL、ECHO_DYNAMIC_TOOL、ECHO_LRU_TOOLS、DEFINITION_TOOL、REQUEST_TOOL、ECHO_TOOL、TOOL、ASSISTANT、ECHO_INTERJECT、ECHO_RECYCLE_MAP、ECHO_REQUEST_PAYLOAD、ECHO_ASSISTANT_DELTA、ECHO_ERROR、ECHO_USAGE(预留未发)、ACTION_RUN_STATUS、ACTION_APPROVAL_REQUIRED、ACTION_SUMMARY_DONE                                                                                                                                                                                                                                                                                                                                                | 缺少：echo_usage 实际发射、echo_truth_*、echo_loop_engineering、echo_session_records_map、echo_tool_intent_recommend、echo_attach_files、echo_async_tasks、action_* 之外的自定义事件约定                                                                                                                                                              |
| `HitlModelInvoker`                                              | 通过 `effectAiModel(session, agent)` 解析模型：调用 `agent.resolveRuntime(session).resolveModel(session)`（Session 运行期上下文优先，否则 Agent 自身）；判断 `model instanceof StreamAiModel` → 调 `stream` 收集 chunk，有增量内容时逐片 `ECHO_ASSISTANT_DELTA`，最后 `StreamChunkMergeHelper.merge/fromChunk` 合并为 `AssistantMessage`（含 usage）                                                                                                                                                                                                                                                                                                                                                   | 只对 `hasDeltaContent(text/thinking/toolCallRequestList 非空)` 的 chunk 发增量事件，**仅含 usage/finishReason 的尾分片被丢弃**；不发射 ECHO_USAGE                                                                                                                                                                                                     |
| `HitlToolCallExecutor`                                          | 并行/串行执行、超时占位、预执行跳过（toolPreCalledResultList）、结构化工具、审批拒绝对齐、单工具限额/失败熔断、工具结果回填 ToolMessage、发射 ECHO_TOOL/TOOL                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               | 结果只有 `CharSequence` 直用否则 `jsonSerializer.serialize`，**无返回类型后处理钩子**；异常文案 `call tool error! {class}: {msg}`；不支持 FileAttachMessage/AsyncTaskMessage 等业务协议类型                                                                                                                                                                      |
| `HitlContextInjector`                                           | 技能推荐（embedding）/技能清单/工具合并 extraToolList/工具过滤（LRU 裁剪 + 固定工具后缀）/主动 RAG；发射 ECHO_SKILL/ECHO_DYNAMIC_TOOL/ECHO_SYSTEM_INJECT/ECHO_LRU_TOOLS/DEFINITION_TOOL                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 | 固定工具仅识别基座四类（DynamicToolLoaderTools/SkillsTools/RagTools/RecycleTools）；无 LLM 意图识别工具推荐；无按绑定类/开关过滤工具；无外部系统提示注入                                                                                                                                                                                                                   |
| `HitlHistoryCompactor`                                          | 截断/压缩（保留 firstSystem/firstUser/lastUser/最后 assistant + summary）、回收工具消息/参数（ref://）并回显 ECHO_RECYCLE_MAP、合并置顶 system（`<system_scope>`）、总结结果识别 `resolvedSummaryResult`、回收时 `RecycleTools.setRecycleMap(recycleMap)` 写入工具上下文                                                                                                                                                                                                                                                                                                                                                                                                                                | 仅有内置总结压缩；与旧前端“前端口令式总结 + 本地归档”语义不同；summary 回合固定提示词                                                                                                                                                                                                                                                                             |
| `RecycleTools` / `RagEmbeddingCache` / `DynamicToolLoaderTools` | `RecycleTools`（基座）：`ref_content` 从 `ToolCallContextHolder` 读取回收映射（`CONTEXT_KEY_RECYCLE_MAP`）；`RagEmbeddingCache`（基座）：`@Data` 进程级共享缓存；`DynamicToolLoaderTools`（基座）：委托 `ToolManager` 动态加载工具；`AiToolsAutoConfiguration` 默认注册 `DynamicToolLoaderTools`（`i2f.springboot.ai.tools.dynamic-tool-loader.enable`）与 `RecycleTools`（`i2f.springboot.ai.tools.recycle.enable`）两个 Bean                                                                                                                                                                                                                                                                              | ops 旧同名类（`ops.openai.tool.impl.RecycleTools`、`ops.openai.rag.RagEmbeddingCache`、`ops.openai.tool.impl.McpProviderTools`）已统一删除/迁移到基座类                                                                                                                                                                                          |
| `HttpOpenAiStreamAiModel`                                       | stream(AiRequest, consumer)：构造 `OpenAiCompletionReqDto`（stream=true、stream_options=null 由 `completionSse` 强制注入 include_usage、tools=OpenAiToolsDefinition(jsonSchema)、messages=OpenAiMessageHelper.toOpenAiMessages）；逐 `data:` 行解析为 `OpenAiCompletionChunkRespDto`；转为 `AssistantMessageChunk`（text/thinking/finishReason/toolCallRequestList/usage），结束 `Reference.finish()`                                                                                                                                                                                                                                                                             | 不支持多请求参数（temperature 等，旧协议也无）；依赖 `AiFile.url` 可直接使用（data-url/URL）；无压缩/读取本地文件；无取消/关闭连接 API                                                                                                                                                                                                                                     |
| `HttpOpenAiModelStreamApi`                                      | completionSse 强制 stream=true + include_usage；移除 null/空集合/空 Map 字段；Bearer apiKey；解析 `data:` 跳过 `[DONE]`                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 | 同步阻塞 `BufferedReader.readLine()`，线程 interrupt 不能立即打断 IO；无显式取消/超时（采用默认 HttpUrlConnectProcessor 行为）                                                                                                                                                                                                                             |
| `OpenAiMessageHelper`（i2f-ai-rest-openai）                       | Ai 消息 → OpenAI 消息：UserMessage 文本；UserMessage.files → `OpenAiRichUserMessage`（.png/.jpg/.jpeg/.webp/.bmp 转 `OpenAiUserContentImageUrl(url)`，其余文本追加 `<upload_files>` JSON）                                                                                                                                                                                                                                                                                                                                                                                                                                                                               | 图片/文件 URL 需调用方准备；无本地文件读取与压缩；未知格式处理需核对                                                                                                                                                                                                                                                                                         |
| `AnyTagAllowHitlToolCallApprovalStrategy`                       | 任一标签命中 allowTags 则免审批；无 def/tags 时必须审批                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 | 与旧前端判定不完全等价（旧逻辑：auto 命中免；否则 definition.tags 必须全部被 autoApprovalToolTags 包含才免）                                                                                                                                                                                                                                                  |
| `FullAccessHitlToolCallApprovalStrategy`                        | 全部免审批                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  | —                                                                                                                                                                                                                                                                                                                             |
| `DefaultHitlAgentSessionStore` / `HitlAgentSessionStore`        | 已有会话存储接口/实现                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            | 未接入 ops 服务端；context 含不可序列化策略对对象；transient 运行接线字段                                                                                                                                                                                                                                                                              |

---

## 二、基座改造方式（逐项）

> 约定：每项包含「现状/缺口」「影响的旧能力」「本次适配层落地方式（不改基座）」「基座原生改造方式（建议）」。
> 优先级：P0=本次必须适配；P1=本次尽量适配/可降级；P2=后续演进。

### B-01 每请求临时构建 HitlAgent 与动态模型（meta.baseUrl/apiKey + completion.model）【P0·基座已实现 RuntimeContext】

- **现状/缺口**：`HitlAgent` 的运行期依赖原本分散为单一字段；多请求并发时不同 `baseUrl/apiKey/model` 会互相覆盖；
  `HitlAgent` 默认字段还会 `createPool` 新建工具线程池。
- **基座最新进展（已核实）**：
    - 新增 `i2f.ai.std.agent.hitl.runtime.HitlRuntimeContext` 运行期依赖统一接口，全部为无参获取方法
      （`model()/toolManager()/ragWorker()/skillsTools()/jsonSerializer()/toolPool()/embeddingCache()`），
      并取代此前短暂的 `HitlModelFactory` + `HitlAgentContext.modelFactory`（后者已删除，模型解析合并到 `model()`）；
    - `DefaultHitlRuntimeContext` 为默认实现（字段默认 `Json2Serializer`、共享 `SHARED_TOOL_POOL`、`embeddingCache()`
      为空时懒创建进程级共享单例），
      `AiToolsAutoConfiguration` 以 `@ConditionalOnMissingBean` 注册默认 Bean（从容器现有 `ToolManager`/`RagWorker`/
      `SkillsTools` 注入）；
    - `DelegatingHitlRuntimeContext(parent)` 为委托包装器，支持 `withModel/withToolManager/withRagWorker/withSkillsTools/
      withJsonSerializer/withToolPool/withEmbeddingCache` 部分覆盖；规则统一为**本类字段非空用本类的，否则委托 parent**（不设
      override 标志）；
    - `HitlAgent.runtimeContext` 与 `HitlAgentSession.runtimeContext`（`transient`，不参与序列化）两级持有：
      `HitlAgent.resolveRuntime(session)` 解析规则为 **Session 指定则用 Session 的，否则用 Agent 自身的**；`HitlAgent`
      保留旧字段式
      get/set 兼容方法（写入要求 Agent 自身上下文为 `DefaultHitlRuntimeContext`）；
    - `HitlModelInvoker.effectAiModel` 改为 `agent.resolveRuntime(session).model()`；`HitlContextInjector`、
      `HitlToolCallExecutor`、`HitlHistoryCompactor` 均改用 `agent.resolveRuntime(session)`
      取工具管理器/技能/RAG/序列化器/线程池/embeddingCache；
    - `HitlAgent.SHARED_TOOL_POOL` 保留，默认实现 `DefaultHitlRuntimeContext.toolPool` 即指向该共享池，不再每请求新建线程池。
- **架构决策**：**每次 `/stream` 请求临时构建一个新的 `HitlAgent` 实例**（共享依赖委托基座默认实现 Bean），请求结束即丢弃；
  服务端不跨请求保存会话状态，历史消息由前端全量携带重建。审批/总结/工具预执行均靠前端全量消息 + 请求字段重建。
- **影响旧能力**：前端每轮可切换模型与端点（`form.meta.baseUrl/apiKey`、`form.modelName`），多会话并行；旧控制器本身也是无状态单次请求处理。
- **本次适配层落地**（已按基座最新 RuntimeContext 能力调整）：
    - `AgentContextMapper` 不再设置模型相关配置（`HitlAgentContext.modelFactory` 已随基座移除）；
    - `AgentChatService` 注入可选的基座 `HitlRuntimeContext` 默认实现 Bean，作为临时 `HitlAgent` 的自身上下文（未注册时使用
      `HitlAgent` 内建 `DefaultHitlRuntimeContext`），**不直接写入共享 Bean**；
    - 创建 Session 后，`AgentChatService.buildSessionRuntime` 以
      `new DelegatingHitlRuntimeContext(agent.getRuntimeContext())`
      包装 Agent 自身上下文，仅调用 `withToolManager(toolWrapper)`（请求级工具包装器）、
      `withModel(AgentModelFactory.create(req))`
      （请求级流式模型）并按需 `withRagWorker/withSkillsTools`，然后 `session.setRuntimeContext(...)`；请求结束随 Session
      丢弃，
      实现请求级隔离且不污染共享 Bean；
    - `AgentModelFactory` 不再作为模型工厂/不再使用 `session.cache` 缓存模型，仅保留 `create(req)`/
      `create(baseUrl,apiKey,model)`
      构建修正版流式模型（`AgentStreamAiModel` 修正 `OpenAiMessageHelper` 缺陷）；
    - `toolPool` 默认即基座 `HitlAgent.SHARED_TOOL_POOL`，`embeddingCache` 保持 null 使用基座进程级共享单例；
      临时 `HitlAgent` 不再直接 `setToolManager/setModel/setToolPool/setJsonSerializer`；
    - 仅在一次请求的流式驱动期间，将 `HitlAgent`/`HitlAgentSession`/驱动线程/SSE
      写出器登记到临时 `AgentActiveRunRegistry`（供 `/interject`、`/cancel`），请求结束 finally 注销；
    - 审批回填：全量消息为种子（末尾 `assistant(tool_calls)`）+ 新实例 + `agent.resolveApproval(session, approvals)`；webjs
      预执行：预置 `session.toolPreCalledResultList` 后 `resume`。
- **基座原生改造方式（建议）**（已实现项保留记录）：
    - ✅ 已提供 `HitlRuntimeContext` + `DefaultHitlRuntimeContext` + `DelegatingHitlRuntimeContext`，以及 Session/Agent
      两级解析
      （已取代原 `HitlModelFactory` + `HitlAgentContext.modelFactory`）；后续可选增强：`model()` 可扩展为带上下文的模型解析
      SPI、
      支持按模型配置缓存/关闭；可提供不可变式 `withXxx` 包装；
    - ✅ 已提供共享 `toolPool`（`DefaultHitlRuntimeContext` 默认指向 `HitlAgent.SHARED_TOOL_POOL`）与共享 `embeddingCache`
      （`DefaultHitlRuntimeContext.embeddingCache()` 懒创建进程级单例）；
    - 可选：提供 `HitlAgent` Builder 统一装配运行期上下文。`copy`/克隆暂不添加。

### B-02 使用量使用统计与 `ECHO_USAGE`【P0】

- **现状/缺口**：`HitlAgentEventType.ECHO_USAGE` 注释称“当前无 usage
  字段，暂不发射”（实际 `AssistantMessage`/`AssistantMessageChunk` 已有 `AiUsage`）；`HitlModelInvoker.streamInvoke`
  只对 `hasDeltaContent` 分片发 `ECHO_ASSISTANT_DELTA`，而 OpenAI 的 usage 通常在最后一个 `content=null` 的分片中返回 → *
  *usage 永远丢失**，合并后的 `AssistantMessage.usage` 有值但无事件。
- **影响旧能力**：前端 `incrUsage`、`echo_usage` 统计、会话总用量 `currentSessionTotalUsages`、`echo_tool_intent_recommend`
  里的 usage 累加。
- **本次适配层落地**：
    - 适配层也接收 `ASSISTANT` 事件（data=`HitlMessage(type=assistant)`，含 `AssistantMessage.usage`）；
    - 每轮 `ASSISTANT` 事件时，若 `usage` 有效（`inputTokens/outputTokens/totalTokens`
      非空），转换为旧前端结构 `{prompt_tokens, completion_tokens, total_tokens}` 发送 `echo_usage`；
    - `ECHO_ASSISTANT_DELTA → OpenAI chunk` 转换时，如 chunk 携带 usage 且有效也一并放入 `usage` 字段（前端 `handleChunk`
      也认 `json.usage`，注意避免重复累加：若同时发 `echo_usage` 与 chunk.usage 会双计，适配层需二选一，默认在 `ASSISTANT`
      时仅发一次 `echo_usage`）。
- **基座原生改造方式（建议）**：
    - `HitlModelInvoker.streamInvoke` 增加：
      ```java
      if (hasUsage(chunk)) { HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_USAGE, chunk.getUsage()); }
      if (hasDeltaContent(chunk)) { HitlEventEmitter.emit(session, HitlAgentEventType.ECHO_ASSISTANT_DELTA, chunk); }
      ```
    - 合并完成后可在 `ASSISTANT` 事件之后统一发一次累计 usage（与增量二选一，建议只在 `ECHO_USAGE` 中发增量、`ASSISTANT`
      带累计值供上层决策）；
    - 修正 `HitlAgentEventType.ECHO_USAGE` 注释与数据结构约定（`AiUsage`）；
    - `StreamChunkMergeHelper` 已累加 usage，可直接复用。

### B-03 多模态/视觉图片与附件处理【P0】

- **现状/缺口**：`HttpOpenAiStreamAiModel` 依赖 `OpenAiMessageHelper.toOpenAiMessages`
  ，其 `UserMessage.files → OpenAiRichUserMessage` 需要 `AiFile.url` 已是模型可访问的 URL / base64
  data-url；基座无本地临时文件读取、图片压缩、文本附件解析能力。
- **影响旧能力**：`enableVisionImage`、`OpenAiOpsProperties.vision`（默认 256KB/960px）、上传临时文件（`TmpFileTools`
  ）、图片压缩 `ImageCompressor.compressImage` + `imageFileToBase64DataUrl`、非图片附件文本化与 `<upload_files>` 标记。
- **本次适配层落地**：
    - `AgentMessageConverter` 转换用户消息时：
        - 从消息/表单 `attachFiles` 取 `UploadTmpFileMetadata`（含 `fileUrl/fileName/size` 等，核对字段）；
        - 图片后缀（.png/.jpg/.jpeg/.webp/.bmp）：若 `enableVisionImage=true`
          且压缩开关允许，读取临时文件 → `ImageCompressor.compressImage(file, "compress.jpg", vision.imageMaxSizeKb, vision.imageMaxDimension)` →
          base64 data-url → 构造 `AiFile{fileName,sizeInBytes,contentType,url}` 放入 `UserMessage.files`；
        - 非图片：读取临时文件解析为文本（复用旧 controller 的解析策略）追加到 content 或作为文本文件项；
        - 仍保留 `OpenAiMessageHelper` 自动生成的 `<upload_files>` 展示结构。
    - 图片压缩逻辑放在 `support/AgentAttachmentAdapter`（或 `AgentMessageConverter`
      内部私有方法），阈值来自注入的 `OpenAiOpsProperties`（后续可迁到 `AgentOpsProperties`）。
- **基座原生改造方式（建议）**：
    - 定义 `AiFileResolver` / `AiContentLoader` SPI：`AiFile resolve(AiFile file, AiModelRequestContext ctx)`（可返回
      data-url/字节/文本），并支持 `HitlAgentContext.vision` 配置（`imageMaxSizeKb`、`imageMaxDimension`、是否压缩）；
    - `HttpOpenAiStreamAiModel` / `OpenAiMessageHelper` 在转换前调用 resolver；或支持 `AiFile` 扩展字段 `data`/`dataUrl`；
    - 将压缩器抽象为可选依赖（基座不强制依赖 i2f-image 模块）。

### B-04 系统提示注入扩展点（Truth / Memories / LoopEngineering / AgentsMarkdown / SessionRecord）【P0】

- **现状/缺口**：`HitlContextInjector` 只负责技能/工具/主动
  RAG；旧控制器在请求中按条件注入多类系统提示并回显对应事件（`echo_system_inject`、`echo_truth_content`、`echo_truth_prompt`、`echo_loop_engineering`、`echo_skill`、`echo_dynamic_tool`
  ），且注入条件为“最后一条为 user/system 或者 30% 概率”。
- **已核实差异**：基座 `HitlContextInjector` 在 `enableLruTools=true` 时无条件注入 `DynamicToolLoaderTools.SYSTEM_PROMPT`
  并发射 `ECHO_DYNAMIC_TOOL`
  （旧控制器仅当 `enableTools && enableLruTools && mcpProviderTools != null && needInjectSystemPrompt`
  才注入 `McpProviderTools.SYSTEM_PROMPT`）；基座技能注入还要求 `ctx.enableTools=true`（旧控制器仅要求 `enableSkills`
  ）。本次透传基座事件并接受该提示文案差异，如需完全一致需在基座改造（SPI 化）后处理。
- **影响旧能力**：Truth（`enableTruth` + `truthContent`，加 `# 关键事实\n\n`
  前缀）、`TruthStoreTools.convertSystemPrompt`、`LoopEngineeringTools.convertSystemPrompt`、`AgentsPrompt.getAgentsMarkdown`、`SessionRecordTools.getSystemPrompt`
  、系统人设/自定义 prompt。
- **本次适配层落地**：
    - `AgentPromptInjector` 在每轮构建种子消息时：
        1. 计算注入条件（最后标准消息为 user/system 或 `ThreadLocalRandom.nextInt(100) < 30`，且未重复注入）；
        2. 生成对应 `SystemMessage`
           （内容、前缀、包装对齐旧实现）插入种子消息列表头部（合并置顶由基座 `enableMergeTopSystemMessage` 或适配层统一管理）；
        3. 通过 `SseSecureWriter` 直接发送对应的旧协议 `echo_*`
           事件（`echo_system_inject`/`echo_truth_content`/`echo_truth_prompt`/`echo_loop_engineering`）供 UI 展示。
    - 注意：基座 `HitlContextInjector` 会另注入技能/工具/RAG 消息（不写历史），两者共存；适配层注入写入了会话消息（会随历史保留），需要做
      **内容去重**（同一轮同一内容不重复追加；例如只在新建会话轮注入一次，或使用标记）。
- **基座原生改造方式（建议）**：
    - 新增 `HitlSystemPromptInjector` SPI：
      ```java
      public interface HitlSystemPromptInjector {
          List<HitlSystemPromptItem> inject(HitlAgentSession session, AiRequest modelReq, HitlAgentContext ctx);
      }
      // HitlSystemPromptItem { eventType, content, position(HEAD/TAIL), conditionKey }
      ```
    - `HitlAgent` 增加 `systemPromptInjectors`；`HitlContextInjector.inject` 中调用并把结果插入 `modelReq`（不写 Session
      历史），逐条发射 `eventType`（带自定义字符串类型）；
    - 支持按 key 去重、条件回调（由 SPI 自决），避免与前端历史双写；
    - 可内建 Truth/Memory/LoopEngineering/AgentsMarkdown 的默认注入器实现，ops 层只提供数据。

### B-05 意图识别工具推荐（LLM Intent）【P1】

- **现状/缺口**：基座 `HitlContextInjector.recommendTools` 仅使用 embedding
  相似度（`RagEmbeddingCache` + `InMemoryRagEmbeddingStore`）；无 LLM
  意图识别推荐（`AgentTools.intent_recognize` + `IToolIntent/ToolIntentHelper`
  ），无 `echo_system_inject("# 工具推荐\n")`、`echo_tool_intent_recommend`、推荐 usage
  回显；也缺旧逻辑的头部/保留数量算法（`headSize=max(3, keepSize*0.25)`）。
- **已核实旧代码细节**：旧控制器意图推荐裁剪处为 `if (recommandToolNames.isEmpty())`（疑似反向逻辑：仅推荐为空时才走
  head/remove/重加流程），本次复刻保留基座推荐语义并记录该差异；基座 `maxLruToolsCount` 裁剪窗口按 `LinkedHashSet` 前 N
  保留（固定工具需通过前置 lruToolNames + 数量补偿绕过，见 B-09）。
- **影响旧能力**：`enableToolRecommendByIntentRecognize=true` 时的工具推荐、相关事件、usage 统计。
- **本次适配层落地**：
    - 映射 `enableToolRecommendByIntentRecognize` → `ctx.enableLruToolRecommend`（降级为 embedding 推荐，保证有推荐能力）；
    - 若需完全复刻：在 `AgentPromptInjector`/驱动前阶段用 `AgentTools.intent_recognize`
      （需核对签名与依赖模型）生成推荐工具名，写入 `session.lruToolNames`
      前部（引导基座保留），并直接发送 `echo_system_inject("# 工具推荐\n")`、`echo_tool_intent_recommend`、usage；失败时静默降级。
    - 实现阶段先核对 `AgentTools.intent_recognize` 依赖（它可能需要 `RagWorker`/HttpOpenAi 模型或独立模型配置），不满足时仅做降级并在本文件标注。
- **基座原生改造方式（建议）**：
    - 新增 `HitlToolRecommendStrategy`
      SPI：`ToolRecommendResult recommend(List<ToolDefinition> tools, HitlAgentSession session, HitlAgentContext ctx)`
      （返回推荐名、系统提示内容、usage、自定义事件数据）；
    - `HitlContextInjector.filterTools` 调用多个策略并发射 `ECHO_TOOL_INTENT_RECOMMEND` 等事件；
    - 支持与旧逻辑一致的头部保留、移除项恢复、截断算法配置。

### B-06 工具结果后处理（FileAttachMessage / AsyncTaskMessage / 特殊返回）【P0/P1】

- **现状/缺口**：`HitlToolCallExecutor.buildToolTask` 仅做 `CharSequence → String`，否则 JSON
  序列化；没有 `FileAttachMessage`、`AsyncTaskMessage` 类型识别与事件回传；无工具结果扩展钩子。
- **影响旧能力**：工具输出文件（`echo_attach_files` + `sendToLlmAttachFiles` 追加 USER
  消息）、异步任务（`echo_async_tasks`）、`echo_truth_sync`、以及自定义返回协议。
- **本次适配层落地**：
    - `AgentToolManagerWrapper` 包装 `ToolManager` 的工具调用入口：调用原工具后检查返回值类型：
        - `FileAttachMessage`：收集 `attachFiles` 到 holder
          扩展状态，生成文本摘要作为工具返回值；驱动期间由 `AgentEventBridge` 在对应 `ECHO_TOOL`
          之后补发 `echo_attach_files`（data 需包含 `attachFiles` 与 `echo_attach_files` 文案，对齐 `OpenAiMessageVo`
          字段：`type='echo_attach_files'`, `echo_attach_files=OpenAiSystemMessage("tool response files")`, `attachFiles=[...]`）；
        - `AsyncTaskMessage`：收集 `asyncTasks`
          ，同理补发 `echo_async_tasks`（`type='echo_async_tasks'`, `asyncTasks=[...]`）；
        - 其他返回值走基座默认序列化；
        - 工具异常：基座文案已为 `call tool error! {class}: {msg}`，与旧实现一致，无需改写。
    - 将附件/任务信息同时拼入工具结果文本，保证模型能看到（替代旧 controller 的“追加 USER 消息”做法，减少基座消息顺序扰动）；如必须保持模型可见的独立
      USER 消息，可在适配层于驱动安全边界前 `appendMessage`（注意可能被当作插话回显，需评估）。
- **基座原生改造方式（建议）**：
    - 新增 `HitlToolResultPostProcessor` SPI：
      ```java
      public interface HitlToolResultPostProcessor {
          HitlToolResultPostHandle handle(HitlAgentSession session, ToolCallRequest call, ToolDefinition def, Object rawRet);
      }
      // 可修改返回给模型的内容，并携带需要发射的事件列表、追加的会话消息
      ```
    - `HitlToolCallExecutor` 在结果转字符串前后调用；并在事件类型中增加 `ECHO_ATTACH_FILES`/`ECHO_ASYNC_TASKS`
      （或交由上层扩展事件）；
    - 支持“工具结果后追加 USER 消息”的安全边界投递语义（避免与 assistant(tool_calls) 消息配对冲突）。

### B-07 自定义事件类型与 `HitlEventEmitter` 公开化【P1】

- **现状/缺口**：`HitlEventEmitter` 位于 `internal` 包，虽可访问但属内部实现；`HitlAgentEventType` 只有固定常量；旧前端需要的若干事件在基座不存在。
- **本次适配层落地**：
    - `AgentEventBridge`
      只消费基座事件并映射；适配层（PromptInjector/ToolWrapper/上下文适配器）在驱动线程中直接使用 `SseSecureWriter`
      发送旧协议事件（无需经过 session.fireEvent）；
    - 如确需在会话内广播，可 `session.onEvent` + `session.fireEvent(new HitlAgentEvent(type,data))`
      （类型为字符串，`HitlAgentEventType` 本身是接口常量，基座不校验枚举）。
- **基座原生改造方式（建议）**：
    - 将 `HitlEventEmitter.emit` 公开为稳定 API（或 `HitlAgentSession.emit(type,data)`）；
    - 在 `HitlAgentEventType` 中补充 ops
      常用事件（`ECHO_ATTACH_FILES`、`ECHO_ASYNC_TASKS`、`ECHO_SESSION_RECORDS_MAP`、`ECHO_TOOL_INTENT_RECOMMEND`、`ECHO_TRUTH_*`
      等），或引入可扩展事件常量类；
    - 统一事件 data 结构的演进规则与文档。

### B-08 工具过滤（按绑定类/标签/开关）【P0】

- **现状/缺口**：基座没有“排除某些工具”的过滤器；`ToolManager.listTools()` 返回全部工具后只做 LRU 裁剪。
- **影响旧能力**：`filterRequestTools` 按绑定类排除：
    - `enableMemories=false` → 排除 `MemoryTools`；
    - `enableTruth=false` → 排除 `TruthStoreTools`；
    - `enableSkills=false` → 排除 `SkillsTools` 绑定工具；
    - `enableRags=false` → 排除 `RagTools` 绑定工具；
    - `enableLruTools=false` → 排除 `McpProviderTools`。
- **本次适配层落地**：
    - `AgentToolManagerWrapper implements ToolManager` 委托注入的 `ToolManager`：`listTools()` 时按 holder
      当前请求/上下文开关过滤（依据 `ToolDefinition`/`ToolRawDefinition` 的 `bindClass`
      或工具名前缀/命名约定，具体实现先核对 `ToolDefinition` 的层级字段）；
    - 被过滤掉的工具不会进入基座 `HitlContextInjector.injectTools`，因此 `DEFINITION_TOOL` 与暴露列表自然一致。
- **基座原生改造方式（建议）**：
    - `HitlAgentContext` 增加 `ToolFilter toolFilter`（`boolean accept(ToolDefinition def)`
      ）或 `excludeBindClasses/toolNameFilter`；
    - `HitlContextInjector.injectTools` 在合并 `extraToolList` 后、LRU 之前应用过滤；
    - 工具定义增加 `bindClass/bindMethod/tags` 标准字段（见 B-10/O-06）。

### B-09 固定工具集合差异（旧固定工具不被 LRU 裁剪）【P0】

- **现状/缺口**：基座 `HitlContextInjector.isFixedTool` 只识别：
    - `DynamicToolLoaderTools`（enableLruTools 时）
    - `SkillsTools` 4 个（enableSkills 时）
    - `RagTools` 2 个（enableRags 时）
    - `RecycleTools`（enableRecycle* 时）
      旧逻辑固定工具还包括：`DynamicToolLoaderTools.toolNames()`（对应旧 `McpProviderTools`）、`SessionRecordTools`、
      `TmpFileTools(hasAttachFiles)`、`TruthStoreTools(enableTruth)`、`MemoryTools(enableMemories)`、
      `LoopEngineeringTools(enableLoopEngineering)`
      ，且固定工具是**额外追加**，不占 `maxLruToolsCount` 名额。
- **本次适配层落地**（不改基座时的绕过）：
    - 在每次驱动前，把上述旧固定工具名（按开关过滤后）**前置写入 `session.lruToolNames`**，使其被基座 `keepNames` 保留；
    - 同时把 `ctx.maxLruToolsCount` 设为 `前端 lruToolMaxSize + 固定工具数量`，保证不会因名额截断丢掉固定工具；
    - 每次过滤后基座发 `ECHO_LRU_TOOLS`，适配层在透传前可剔除固定工具名或保留（前端 `lruToolNames`
      会回传，需在下一轮合并时保持“固定工具前置”的一致性）；
    - 该方案与旧逻辑在“LRU 列表内容”上略有差异（固定工具会出现在 lruToolNames 中），UI 展示影响很小，记录在此。
- **基座原生改造方式（建议）**：
    - `HitlContextInjector` 增加可配置的固定工具判定：
      ```java
      // HitlAgentContext
      protected Set<String> fixedToolNames;
      protected Set<String> fixedToolNameSuffixes;
      protected Set<String> fixedToolBindClasses;
      protected Predicate<ToolDefinition> fixedToolPredicate;
      ```
    - `isFixedTool(tool, ctx)` 依次匹配内置后缀 + 上述配置；固定工具不占 `maxLruToolsCount` 名额（与旧逻辑一致）。

### B-10 审批策略与前端语义对齐【P0】

- **现状/缺口**：基座默认策略 `AnyTagAllowHitlToolCallApprovalStrategy(singletonList("auto"))`
  语义为“任一标签命中即免审批”；旧前端为：`auto` 在 `autoApprovalToolTags` 中则免；否则要求 `definition.tags`
  全部包含在 `autoApprovalToolTags` 中才免；`enableFullAccess` 全免；且前端会再次弹窗确认审批项。
- **本次适配层落地**：
    - `support/AgentApprovalStrategy implements HitlToolCallApprovalStrategy`：持有 `autoApprovalToolTags`
      （请求字段），按旧前端判定实现；`enableFullAccess=true` 使用 `FullAccessHitlToolCallApprovalStrategy` 或策略内部直接返回
      false；
    - 审批策略对象放入 `HitlAgentContext.toolCallApprovalStrategy`（每次新建/更新上下文时设置）；
    - 基座 `ACTION_APPROVAL_REQUIRED` 的 data 含 `toolCalls` 与 `approvals`（`reject`
      预置：需审批=true），适配层转为前端审批项（`tool_call_id/toolName/arguments` 等），并保留 `definition_tool` 事件（前端已有
      tags 用于弹窗判定）；
    - 用户审批结果（`toolApprovalList`）→ `HitlToolCallApproval{id, reject, rejectReason}` → `agent.resolveApproval`；
    - 核对 `HitlToolCallExecutor` 对 `rejectReason` 的使用方式（拒绝时工具结果文本是否包含原因），必要时在适配层记录/兼容文案。
- **基座原生改造方式（建议）**：
    - `HitlAgentContext` 增加 `Set<String> autoApprovalTags` / `approvalMode`，内置与前端等价的策略工厂；
    - `ACTION_APPROVAL_REQUIRED` data 增加每个 toolCall 的 definition 摘要（name/description/tags/bindClass）减少上层二次查询；
    - 明确审批拒绝原因在 ToolMessage 中的格式约定。

### B-11 会话扩展状态（sessionRecordsMap / webjsToolResults / asyncTasks / attachments / truth 等）【P0·基座已提供 extensions】

- **现状/缺口**：`HitlAgentSession` 原本无通用扩展容器；旧前端的 `sessionRecordsMap`、`webjsToolResults`、`asyncTasks`
  、attachFiles、truthContent 等状态在基座无处存放/回传（部分可通过 `recycleMap/lruToolNames` 对应）。
- **基座最新进展（已核实）**：
    - `HitlAgentSession` 新增 `extensions`（`Map<String,Object>`，参与快照序列化）与链式方法
      `extension(String key, Object value)`；同时新增 `transient cache`（`Map<String,Object>`，不参与序列化，
      仅供内存复用，如缓存请求级模型实例）。
- **本次适配层落地**：
    - 请求级扩展状态保存在本次请求的 `AgentActiveRun`（`OpenAiOperateDto`
      引用、`hasAttachFiles`、`toolFileMessages`、`asyncTaskMessages`、`recycleMap`、`sessionRecordsMap` 等），**不跨请求保留
      **；
  - 创建临时 session 后通过 `session.extension` 写入请求级扩展键：
    `agent.sessionId`（会话标识）、`agent.action`（前端动作）、`agent.model`（模型名）、
    `agent.sessionRecordsMap`（与会话记录映射共享同一实例）；**不写入 apiKey 等敏感信息**；
    - `AgentToolContextAdapter` 在每次驱动前（驱动线程内）把扩展状态写入 `ToolCallContextHolder`
      （供 `SessionRecordTools`/`WebjsTools`/`MemoryTools` 等工具读取）；驱动结束收尾清空；
    - 工具执行后采集变化（SessionRecordTools 的记录）通过 `echo_session_records_map` 回传前端；
    - `webjsToolResults` 映射到 `session.toolPreCalledResultList`（`HitlToolPreCalledResult{id, content}`）；
    - `recycleMap`/`lruToolNames` 直接同步到新建 `HitlAgentSession` 对应字段（新实例上预置）；
    - 前端的 `sessionRecordsMap`/`recycleMap`/`lruToolNames`/`truthContent`/`memoryBucket` 等字段每轮随请求全量回传（与旧控制器无状态语义一致）。
- **基座原生改造方式（建议）**（已实现项保留记录）：
    - ✅ `HitlAgentSession.extensions` 与 `extension(key,value)` 已提供；可选增强：`getExtension(key, default)`、
      按类型读取等便捷方法；
    - 若未来启用 `HitlAgentSessionStore`，extensions 可随会话快照持久化（cache 为 transient 不持久化）。

### B-12 协作式取消 / 中断【P1】

- **现状/缺口**：基座只在 `runGenerateLoop`
  检查 `Thread.currentThread().isInterrupted()`；`HttpOpenAiModelStreamApi.completionSse`
  同步阻塞读 `BufferedReader.readLine()`，线程 interrupt 不能立即打断 socket 读；无 `cancel(session)` API。
- **本次适配层落地**：
    - 驱动放到独立线程池（`CompletableFuture.runAsync`），请求运行期的 `AgentActiveRun` 记录 `driverThread`；请求结束注销；
    - 新增 `/cancel` 端点：`driverThread.interrupt()`（基座会在下一轮循环检查并置 `interrupted`
      ）；同时前端 `AbortController.abort()` 断开 SSE；
    - SSE 写失败/断开时适配层停止写事件但**不强制中断**驱动（避免半途状态）；如用户显式取消，则 interrupt；
    - 驱动线程 finally 复位线程中断状态（`Thread.interrupted()`），避免污染线程池复用线程。
- **基座原生改造方式（建议）**：
    - `HitlAgentSession` 增加 `volatile boolean cancelRequested` 与 `cancel()` 方法；`runGenerateLoop` / `inferRound` /
      流式消费循环中检查；
    - `StreamAiModel` / `HttpOpenAiModelStreamApi` 支持取消令牌与关闭底层连接（如 `HttpURLConnection.disconnect()` 或关闭流）；
    - 取消原因/状态在 `ACTION_RUN_STATUS` 中区分 `interrupted` 与 `cancelled`。

### B-13 会话持久化与恢复【P2】

- **现状/缺口**：`DefaultHitlAgentSessionStore`/`HitlAgentSessionStore` 存在但未接入 ops；`HitlAgentSession.context`
  持有可能不可序列化的对象（审批策略、custom、toolManager 等），transient
  运行接线字段（running/mutex/eventConsumers/pendingMessageActionMap）不参与快照。
- **本次适配层落地**：
    - **不使用服务端会话持久化**：每请求临时构建 `HitlAgent`，会话状态完全由前端 `localStorage` +
      全量请求消息承载；应用重启/请求结束均无服务端状态丢失问题；
    - 审批暂停态不保留服务端实例：前端确认后以全量消息（末尾 `assistant(tool_calls)`）+ `toolApprovalList` 发起新 `/stream`
      ，服务端重建实例并 `resolveApproval`；
    - 仅运行中的请求在 `AgentActiveRunRegistry` 中临时登记，finally 注销，不存在长期会话表/TTL 清理。
- **基座原生改造方式（建议）**：
    - 将 `HitlAgentContext` 中不可序列化字段（策略、custom）提供序列化适配/分离；
    - 提供会话快照序列化/反序列化工具（含 runStatus=approval/summary_done 的恢复）；
    - ops 层接入 `HitlAgentSessionStore` 实现多实例/重启恢复。

### B-14 总结轮（summary-history）语义【P0】

- **现状/缺口**：基座：`HitlRequest.Action.summary = "summary"`、`HitlMessage.fromSummary(needContinue)`
  （固定中英提示词）、`resolvedSummaryResult` 识别总结结果并置 `summary_done` 暂停、`ACTION_SUMMARY_DONE`
  。旧前端：`action="summary-history"`、末尾固定总结提示 user 消息（`createSummaryHistoryMessage`）、`needContinue`
  影响提示词与后续继续；总结可能伴随工具调用（模型可能先调工具存记忆），前端靠 `session.lastOptions` 延迟归档。
- **本次适配层落地**：
    - 后端对 `action == "summary-history"` 不做基座 summary 语义转换：把前端全量消息（含末尾固定总结提示 user
      消息）按普通 `UserMessage` 种子驱动临时 `HitlAgent`；
    - 不构造 `HitlMessage.fromSummary`、不设置 `HitlRequest.Action.summary`，因此不进入 `summary_done`
      暂停、不发 `ACTION_SUMMARY_DONE`；仅保持旧控制器语义：总结轮忽略 `interject`；
    - 总结结果作为普通 assistant 输出（delta + `assistant_done`）；若总结过程中触发需审批工具，按普通审批流程：流结束 →
      前端审批弹窗 → 全量消息 + `toolApprovalList` 重建续跑（此前模型已产生的 assistant 内容由前端消息承载）；
    - 前端归档逻辑沿用现有 `options.action == 'summary-history'` 分支；`needContinue` 仅前端用于追加 `continue` user
      消息发起下一轮 `/stream`；
    - 后端兼容保留：若意外收到基座 `ACTION_SUMMARY_DONE`，仍转发 `action_summary_done` 并结束流。
- **基座原生改造方式（建议）**：
    - `HitlRequest.Action.summary` 支持自定义提示词模板（语言、needContinue 行为）或 `HitlSummaryOptions`；
    - `ACTION_SUMMARY_DONE` 携带 summary 消息、usage、是否自动继续（needContinue）语义；
    - 提供摘要后归档事件/扩展字段，便于上层分离归档与运行历史。

### B-15 请求载荷回显（`ECHO_REQUEST_PAYLOAD`）格式差异【P2】

- **现状/缺口**：基座 `ECHO_REQUEST_PAYLOAD` 的 data 是内部 `AiRequest`（modelReq）；旧前端 `echo_request_payload`
  用于展示调试（`metas.echoRequestPayload = json`），旧数据是 OpenAI 风格的 completion 请求对象。
- **本次适配层落地**：`AgentEventBridge` 收到 `AiRequest` 时转换为 OpenAI 请求形态（model、messages
  经 `OpenAiMessageHelper.toOpenAiMessages`、tools=jsonSchema 列表）再发送；若转换异常则退化为发送原 `AiRequest` 的 JSON
  结构（前端仅做 JSON 展示，查看前端展示代码确认是否强依赖字段）。
- **基座原生改造方式（建议）**：`ECHO_REQUEST_PAYLOAD` 支持由模型适配器（`StreamAiModel`）提供“可展示载荷转换器”，或将事件数据定义为协议无关的请求描述对象。

### B-16 异常与错误事件【P1】

- **现状/缺口**：基座 `drive` 捕获异常后 `runStatus=error`、`errorMessage`，是否发射 `ECHO_ERROR`
  需要在实际调用中观察（事件类型已定义 `ECHO_ERROR = "echo_error"`，data=String）。
- **本次适配层落地**：监听 `ECHO_ERROR` 并转为旧链路错误信封（`OpsSecureReturn.error(msg)`）；若驱动返回 `runStatus=error`
  但未收到 `ECHO_ERROR`，在结束时根据 `session.errorMessage` 补发错误信封。
- **基座原生改造方式（建议）**：统一异常事件结构（错误码、消息、异常类、是否可重试），并在所有失败分支（模型调用、工具、压缩）保证发射。

### B-17 历史自动压缩/总结与前端归档的协作【P1】

- **现状/缺口**：基座 `enableSummaryHistory`、`truncateOrCompressMessageList`
  会自动截断/压缩历史；旧前端也有 `maxHistoryCount=50` 的本地截断与 `summary-history` 归档。两者同时启用会造成双重裁剪/总结。
- **本次适配层落地**：
    - 默认将本次会话 `ctx.enableSummaryHistory=false`、`ctx.enableTruncateHistory=false`（由前端按 `metas.maxHistoryCount`
      截断后发送消息；总结由前端 action 驱动）；
    - `maxHistoryCount` 设为安全上限（如 50）以防异常输入；保留 `enableRecycleToolMessage/Argument` 等回收能力；
    - 后续可选：改用基座压缩并去掉前端截断（在 `AgentOperateDto` 扩展开关控制）。
- **基座原生改造方式（建议）**：
    - `HitlAgentContext` 增加 `historyMode`（CLIENT_TRUNCATED / SERVER_SUMMARY）或明确关闭自动总结的开关；
    - 提供摘要历史与外部归档的边界事件（`ACTION_HISTORY_ARCHIVED`）。

### B-18 多轮驱动与前端单步交互模型的差异（架构级）【P0】

- **现状/缺口**：旧架构 `/stream` 一次请求只做“（如末条为 tool_calls）执行工具 + 单次模型推理”，由前端负责 ReAct 循环驱动（前端收到
  tool_calls 后审批/续跑下一轮）；新基座 `HitlAgent.append` 一次调用内部 `runGenerateLoop`
  自动完成多轮直到 `finish/approval/limited/interrupted/error`。
- **影响**：前端原 `handleChunk` 单占位模型、`[DONE]` 回放 `toolCallsMap`、`requestSessionContinue` 自动续跑逻辑不再适用。
- **本次适配层落地**：
    - 保留基座完整多轮循环（这是基座核心价值）；每次 `/stream` 临时构建 `HitlAgent` 并以全量消息为种子驱动；前端改为消费连续事件流：
        - 每轮 `ASSISTANT` 发 `assistant_done` 事件供前端定稿当前助手消息并开启下一占位；
        - `REQUEST_TOOL` 直接发 `request_tool` 事件（不再依赖 `[DONE]` 本地回放）；
        - 只有 `ACTION_APPROVAL_REQUIRED`（审批暂停）会提前结束流，前端弹窗确认后以全量消息 + `toolApprovalList`
          发起新的 `/stream`；
        - 移除前端“工具调用后自动 `requestSessionContinue`”的逻辑。
    - 若未来需要“单步模式”兼容：可在适配层把 `ctx.maxInferCount` 增量限制为 1（达到后为 `limited` 而非 `approval`
      ，需区分），或使用 `enableStructureResult` 类似暂停机制。
- **基座原生改造方式（建议）**：
    - `HitlAgentContext` 增加 `maxInferCountPerDrive` 或 `singleStep` 模式以及暂停原因区分（`limited` 增加限流原因字段）；
    - 提供 `ACTION_ROUND_DONE` 事件标识单次推理/工具轮结束，便于上层驱动步进。

### B-19 模型调用参数透传（可选）【P2】

- **现状/缺口**：`HttpOpenAiStreamAiModel` 构造 `OpenAiCompletionReqDto` 只设置
  model/stream/tools/messages（旧前端也仅发送这些字段，故当前无影响）。
- **本次适配层落地**：无需处理。
- **基座原生改造方式（建议）**：如未来支持 temperature/top_p/max_tokens/response_format，可在 `AiRequest` 增加参数 Map
  并在 `HttpOpenAiStreamAiModel` 透传。

### B-20 stream_options 与工具列表字段清理【已满足，仅备注】

- `HttpOpenAiModelStreamApi.completionSse` 已强制 `stream=true` + `stream_options={include_usage:true}`，并移除
  null/空集合/空 Map 字段；`HttpOpenAiStreamAiModel` 传入空 tools 会被清掉。与旧 controller 发送行为一致，无需改动。

---

## 三、openai 包复用与改造方式（逐项）

> 原则：能复用则复用；协议/上下文不匹配的通过“适配层包装/桥接”解决；旧 `/stream` ReAct 核心逻辑由基座替代，不再复用。

### O-01 请求/响应 DTO（`openai/data/*`）

| 类                                                                                            | 复用方式            | 改造点/注意事项                                                                                                                                                                                          |
|----------------------------------------------------------------------------------------------|-----------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `OpenAiOperateDto`                                                                           | **直接复用（继承）**    | 新增 `AgentOperateDto extends OpenAiOperateDto`，扩展 `sessionId`、`summaryNeedContinue`、`autoApprovalToolTags`；Jackson 反序列化兼容旧字段                                                                       |
| `OpenAiMeta`                                                                                 | 直接复用            | baseUrl/apiKey                                                                                                                                                                                    |
| `OpenAiCompletionVo`                                                                         | 直接复用            | model/messages/tools/stream/stream_options；实际只使用 model/messages（新基座由 AiRequest.toolList 提供工具）                                                                                                     |
| `OpenAiMessageVo`                                                                            | **复用作为事件/入参载体** | 入参反序列化存在字段缺失风险：`OpenAiAssistantMessage` 没有 `reasoning_content` 字段（前端 assistant 消息含该字段）→ `AgentMessageConverter` 使用 `ObjectMapper` 树读取原始消息，再构造 `HitlMessage`，避免丢字段；输出事件中 `OpenAiMessageVo` 字段可直接使用 |
| `OpenAiAssistantMessage` / `OpenAiUserMessage` / `OpenAiSystemMessage` / `OpenAiToolMessage` | 直接复用            | 用于事件数据构造（如 `echo_system_inject` 用 `OpenAiSystemMessage`，`tool` 事件用 `OpenAiMessageVo{type:'tool', tool: OpenAiToolMessage}`）                                                                       |
| `OpenAiToolApprovalDto`                                                                      | 复用（字段映射）        | `tool_call_id` → `HitlToolCallApproval.id`；`reject`、`rejectReason` 直接映射；前端额外携带的 `function/definition` 字段后端可忽略                                                                                     |
| `OpenAiToolDefinitionDto`                                                                    | 复用（输出）          | 由 `ToolDefinition`/`ToolRawDefinition` 转换：name/description/parameterNames/tags/bindClass/bindMethod（旧前端用 tags 判定审批；实现前核对基座 `ToolDefinition` 是否能拿到 bindClass/bindMethod，拿不到则置空或反射补齐）               |
| `OpenAiWebjsToolResult`                                                                      | 复用（入参）          | 转为 `HitlToolPreCalledResult{id=tool_call_id, content}` 写入 session.toolPreCalledResultList                                                                                                         |
| `OpenAiCompletionDto` / `OpenAiCompletionVo` 相关旧结构                                           | 按需复用            | 仅用于请求解析/调试回显转换                                                                                                                                                                                    |

### O-02 常量与事件类型（`openai/data/message/OpsOpenAiConsts`、`OpenAiConsts`）

- **复用**
  ：旧前端认识的所有事件类型字符串均沿用 `OpsOpenAiConsts`（`echo_tool`、`request_tool`、`definition_tool`、`echo_skill`、`echo_lru_tools`、`echo_request_payload`、`echo_dynamic_tool`、`echo_loop_engineering`、`echo_truth_prompt/content/sync`、`echo_session_records_map`、`echo_recycle_map`、`echo_tool_intent_recommend`、`echo_attach_files`、`echo_async_tasks`、`echo_progress`、`echo_interject`、`echo_system_inject`、`echo_usage`、`ACTION_SUMMARY_HISTORY`
  等）。
- **改造**
  ：新增 `AgentEventTypes`：`ACTION_APPROVAL_REQUIRED = "action_approval_required"`、`ACTION_SUMMARY_DONE = "action_summary_done"`、`ACTION_RUN_STATUS = "action_run_status"`、`ASSISTANT_DONE = "assistant_done"`、`ECHO_ERROR = "echo_error"`
  （若旧前端无该 type 则走错误信封，见 agent-event-bridge）。
- **注意**：旧前端 `handleChunk` 对未知 type 会落入 delta 解析分支（可能安全忽略），但为兼容不建议发送旧前端不认识的
  type（除新前端支持的 `assistant_done`、`request_tool` 等）。

### O-03 工具结果消息结构（`EchoOpenAiToolMessage` / `RequestOpenAiToolMessage`）

- **复用**：作为 SSE 事件 data 结构直接构造：
    - `EchoOpenAiToolMessage`（role=echo_tool，content=`call_id=...\nfunction_name=...\ncall_result=...`）；
    - `RequestOpenAiToolMessage`（role=request_tool，call=OpenAI tool_call
      形态，content=`call_id=...\nfunction_name=...\narguments=...`）。
- **改造**：适配层新增工厂方法（`AgentMessageConverter`），由基座 `HitlMessage(type=tool)` / `ToolCallRequest`
  构造上述对象；字段名和文案需与旧 controller 完全一致（前端显示/去重依赖 `content`、`call`、`type` 字段）。
- **注意**：前端 `echo_tool` 去重逻辑使用 `json[json.type].content` 比较，确保 `echo_tool` 对象本身带有 `echo_tool`/`type`
  正确字段（旧 controller 通过 `OpenAiMessageVo` 包装）。实现前核对旧 `echoJsonMessage` 发送的完整 JSON 结构。

### O-04 `OpenAiOpsController`（1813 行）

- **不直接复用整体**，按职责拆分：
    - **复制改造到 `AgentOpsController`**：`getMenus`（href 改 `./agent/index.html`）、`/`
      转发、`/models`、`/tmp-file/upload`、`/tmp-file/download`、`/tmp-file/inline`、`/tool/tags`、`/async/task/query`
      ；以及工具上下文辅助逻辑中的 `HttpServletToolContextUtil.fillToolContext` 调用。
    - **由 AgentChatService + HitlAgent 替代（不复用）**：`/stream` 内的消息转换（`convertOpenAiUserMessage`
      ）、系统提示注入（SessionRecord/Truth/AgentsMarkdown/LoopEngineering/技能 embedding
      推荐）、工具注入与过滤（`filterRequestTools`、固定工具后缀、LRU 裁剪、意图识别推荐）、工具执行（并行/审批/webjs
      覆盖/FileAttachMessage/AsyncTaskMessage）、回收与回显（回收工具消息/参数、sessionRecordsMap/recycleMap）、system 合并、模型
      SSE 代理与 `[DONE]` 发送。
    - **改造为适配层能力**：`echoJsonMessage`/SSE 写出 → `SseSecureWriter`（保持加密/明文信封与 attrs.type
      一致）；旧事件回显 → `AgentEventBridge` + 适配器补发。
    - **新增**：`/interject`、`/cancel`。
- **依赖字段**
  ：继续复用注入的 `OpsSecureTransfer`、`ObjectMapper`、`HostIdHelper`、`OpenAiOpsProperties`、`AsyncTaskDispatcher`、
  `ToolManager`、`SkillsTools`、`DynamicToolLoaderTools`（基座类，Bean 由 `AiToolsAutoConfiguration` 默认注册）、
  `TmpFileTools`、`AgentTools`、`RagWorker`（`@Autowired(required=false)`
  语义保持一致，缺失时降级）。

### O-05 `OpenAiMessageHelper`（`i2f.ai.rest.openai.model.OpenAiMessageHelper`）

- **复用**：`HttpOpenAiStreamAiModel` 内部自动调用 `toOpenAiMessages`（Ai 消息 → OpenAI 消息）；适配层无需重复实现标准消息转换。
- **已核实的基座缺陷（不可修改基座，故在 agent 层规避）**：
    - 第108行 `textContent.setText(textContent + "\n\n" + appendText);` 拼接的是 `OpenAiUserContentText`
      对象 `toString()` 而非 `getText()`，会污染用户消息文本；
    - 非图片文件在 `toOpenAiUserMessage` 循环中被忽略（`fileList` 仅收集图片），与旧控制器“图片附件 + `<upload_files>`
      文本清单”行为不一致。
    - **规避方案（已落地 `AgentModelFactory.AgentStreamAiModel`）**：子类覆写 `stream()`
      ，使用修正版消息转换：`UserMessage.text` 由 `AgentMessageConverter` 按旧控制器协议预拼接 `<upload_files>`
      清单；`UserMessage.files` 仅放图片附件（`AiFile.url` 为压缩后的 base64
      data-url）；转换时直接组装 `OpenAiRichUserMessage`（文本项 + `image_url` 内容项），不再走 `OpenAiMessageHelper`
      的 `<upload_files>` 追加逻辑。
- **改造/配合**：
    - 保证 `UserMessage.files` 中每个 `AiFile.url` 是模型可访问的 data-url/URL（由 `AgentMessageConverter` 完成图片压缩 +
      base64）；
    - 非图片附件：在转换 `UserMessage` 前把解析文本并入 content 或作为 `AiFile` 文本项处理；
    - 核对 `<upload_files>` 附加文本格式与旧 controller 的 `prettyJson(filesList)`
      是否一致，如不一致在 `AgentMessageConverter` 中预处理 content（避免出现两份附件说明）。
- **迁移建议**：待基座改造（B-03，修复第108行并支持非图片附件/文本清单）落地后由基座内部的 resolver 统一处理，agent 层无需再关心。

### O-06 图片压缩与临时文件（`ImageCompressor`、`TmpFileTools`、`OpenAiOpsProperties.vision`）

- **复用**：
    - `TmpFileTools`：`saveFile`（上传）、`uploadTmpFiles`/下载/路径解析等（旧 controller
      的 `/tmp-file/upload`、`/tmp-file/download`、`/tmp-file/inline` 直接调用其方法）；
    - `OpenAiOpsProperties`（`ai.openai.vision.imageMaxSizeKb=256`、`imageMaxDimension=960`）；
    - `i2f.image.common.ImageCompressor.compressImage(file, "compress.jpg", maxSizeKb, maxDimension)` 及旧 controller
      的 `imageFileToBase64DataUrl` 逻辑（复制到 `AgentMessageConverter`/`AgentAttachmentAdapter`，因为旧方法是 controller
      私有）。
- **改造**：
    - 上传摘要校验：旧 `/tmp-file/upload` 使用 MD5，违反“不使用 MD5/SHA1”的安全规范，`AgentOpsController` 改为 **SHA-256**
      （小写 hex）；`AgentOperateDto.md5` 字段名保留兼容旧协议，前端（第 3 节）需同步改为计算 SHA-256；
    - 图片读取来源是临时文件库（`UploadTmpFileMetadata` 的 `fileUrl`/文件路径，实现前核对字段），而不是 MultipartFile（旧
      controller 在流请求中直接拿到消息里的上传文件元数据）；
    - 对压缩/读取失败做容错（记录日志并降级为仅提示文件名）；
    - 路径校验防止路径穿越（只允许临时文件目录内、白名单扩展名）。
- **迁移建议**：后续新增 `AgentOpsProperties`（或复用同一前缀），逐步替代 `OpenAiOpsProperties`。

### O-07 工具类（`openai/tool/impl/**`）

| 工具类                                                                                                                                                                                                                                                                                                                                                                                  | 复用方式                                  | 改造/注意事项                                                                                                                                                                                                                                                                                                                                                             |
|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `DatetimeTools`、`RandomTools`、`UidTools`、`LunarTools`、`CodecTools`、`CommandTools`、`PowershellTools`、`PythonTools`、`NodejsTools`、`GroovyTools`、`JceTools`、`DatabaseQueryTools`、`DatabaseUpdateTools`、`DatabaseMetadataTools`、`WebDownloadTools`、`LocalFileTools`、`SshTools`、`SkillManageTools`、`WebjsTools`、`OpsMcpServer*`、`sql/**`、`FileToolUtils`、`UrlSigner`、`SshToolsProperties` | **直接复用**（注册进 ToolManager）             | 无需改动；确认它们不依赖被基座移除的旧上下文键（实现前用 Grep 检索 `ToolCallContextHolder` 使用）                                                                                                                                                                                                                                                                                                    |
| `TmpFileTools`                                                                                                                                                                                                                                                                                                                                                                       | 直接复用                                  | 被 `/tmp-file/*` 与 `hasAttachFiles` 固定工具使用；与 `AgentAttachmentAdapter` 协作                                                                                                                                                                                                                                                                                             |
| `SessionRecordTools`                                                                                                                                                                                                                                                                                                                                                                 | **复用 + 上下文桥接**                        | 读取 `SessionRecordTools.TOOL_CONTEXT_KEY` 与 `ToolCallContextHolder` 中的旧请求上下文；由 `AgentToolContextAdapter` 在驱动前注入 `sessionRecordsMap`、驱动后采集变化并通过 `echo_session_records_map` 回传。需核对具体键名/静态 setter（`replaceAllInContextHolder`）                                                                                                                                          |
| `TruthStoreTools`                                                                                                                                                                                                                                                                                                                                                                    | **复用 + 上下文/提示桥接**                     | 涉及 truth 系统提示（`convertSystemPrompt`）与 `echo_truth_prompt`/`echo_truth_sync`；由 `AgentPromptInjector` 注入提示并补发事件，`AgentToolContextAdapter` 注入上下文                                                                                                                                                                                                                       |
| `LoopEngineeringTools`                                                                                                                                                                                                                                                                                                                                                               | **复用 + 提示桥接**                         | `enableLoopEngineering` 时注入系统提示并回显 `echo_loop_engineering`；由 `AgentPromptInjector` 实现                                                                                                                                                                                                                                                                               |
| `WebjsTools`                                                                                                                                                                                                                                                                                                                                                                         | 直接复用（注册）                              | 前端 webjs 表单拦截依赖 `webjsToolResults`，适配层映射到 `session.toolPreCalledResultList` 后基座会跳过重复执行（核对 `HitlToolCallExecutor.executeCall` 对预执行结果的处理）                                                                                                                                                                                                                             |
| `AgentTools`（a2a）                                                                                                                                                                                                                                                                                                                                                                    | **复用（部分降级）**                          | a2a 工具直接用；`intent_recognize` 用于意图推荐，核对签名与依赖后决定启用或降级到 embedding 推荐（见 B-05）                                                                                                                                                                                                                                                                                           |
| `RecycleTools`（基座 `i2f.ai.std.agent.hitl.tools.RecycleTools`）                                                                                                                                                                                                                                                                                                                        | **统一使用基座类（ops 旧同名类已删除）**              | 基座 `RecycleTools.ref_content` 从 `ToolCallContextHolder` 读取 `CONTEXT_KEY_RECYCLE_MAP`（基座 `HitlHistoryCompactor.recycleHistory` 回收时自动 `setRecycleMap`）；`AgentToolContextAdapter.begin` 在驱动线程注入与 `session.recycleMap` 相同的实例；`AiToolsAutoConfiguration` 默认注册 `RecycleTools` Bean（`i2f.springboot.ai.tools.recycle.enable`），`AgentChatService` 注入后传入工具包装器复用，未注册时由包装器本地补齐 |
| `MemoryTools`（`i2f.springboot.ai.rags.MemoryTools`）                                                                                                                                                                                                                                                                                                                                  | **复用 + 上下文桥接**                        | 驱动前 `MemoryTools.setMemoryBucket(memoryBucket)` 到当前线程上下文（基座 `HitlToolCallExecutor` 会 `copyOf()` 到工具线程）                                                                                                                                                                                                                                                              |
| `DynamicToolLoaderTools`（基座 `i2f.ai.std.agent.hitl.tools.DynamicToolLoaderTools`，替代旧 `McpProviderTools`）                                                                                                                                                                                                                                                                             | **统一使用基座类（旧 `McpProviderTools` 已删除）** | 旧固定工具之一（`toolNames()`），基座已内建识别为固定工具；委托 `ToolManager` 动态加载工具；`AiToolsAutoConfiguration` 默认注册 Bean（`i2f.springboot.ai.tools.dynamic-tool-loader.enable`），`AgentChatService` 注入后传入工具包装器复用，未注册时补齐本地实例（委托共享 `ToolManager`）                                                                                                                                               |
| `FileAttachMessage` / `AsyncTaskMessage` 返回类                                                                                                                                                                                                                                                                                                                                         | **适配层拦截**                             | 见 B-06/O-09；`AgentToolManagerWrapper` 识别返回值类型。实现前需确认这些类所在包与工具方法签名（可能在 `openai/tool/impl/FileToolUtils` 或 springboot-ai 模块）                                                                                                                                                                                                                                          |

### O-08 工具管理器与技能/知识库组件

- **复用**：Spring
  注入的 `ToolManager`（`ToolManagerContract`）、`SkillsTools`、`DynamicToolLoaderTools`（基座 Bean，替代旧
  `McpProviderTools`）、`RagWorker`、`TmpFileTools`、`AgentTools`、`RecycleTools`（基座 Bean，ops 旧同名类已删除）；
- **改造**：
    - `AgentToolManagerWrapper implements ToolManager`：委托原始 `ToolManager`，在 `listTools()`
      按请求开关过滤（对齐 `filterRequestTools` 的绑定类排除），在调用工具时拦截特殊返回（实现前先核对 `ToolManagerContract`
      方法签名与 `ToolDefinition` 可获取的绑定类信息）；对基座自动配置提供的 `DynamicToolLoaderTools`/`RecycleTools` Bean
      优先复用，未提供时本地补齐同名工具实例（`AgentChatService.collectLocalToolBeans()`）；
    - 基座的 `SkillsTools/RagTools`
      固定工具由基座内部处理；旧 `skillsEmbeddingCache` 统一使用基座 `i2f.ai.std.agent.hitl.tools.RagEmbeddingCache`
      （ops 旧同名类已删除），可通过运行期上下文 `HitlRuntimeContext.embeddingCache`（如
      `DelegatingHitlRuntimeContext.withEmbeddingCache`）注入共享，否则由
      `DefaultHitlRuntimeContext.resolveEmbeddingCache()` 懒创建进程级共享单例。
- **迁移建议**：后续把 `ToolManager` 适配逻辑并入 agent 包，移除对 openai 绑定类的过滤依赖（改为按标签/开关元数据）。

### O-09 异步任务（`openai/async/*`）

- **复用**：`AsyncTaskDispatcher`、`AsyncTaskItem`、`AsyncTaskMessage`、`AsyncTaskHelper`、`AsyncTaskResolver`；
- **改造**：
    - `/async/task/query` 端点逻辑复制到 `AgentOpsController`（遍历 `req.asyncTasks` 调 `asyncTaskDispatcher.query`
      ，返回与旧格式一致）；
    - 工具返回 `AsyncTaskMessage` → `AgentToolManagerWrapper` 收集 `asyncTasks` → `echo_async_tasks`
      事件（`OpenAiMessageVo` 或直接结构，需核对旧 controller 发送格式）；
    - 前端 `startAutoRefreshAsyncTaskStatus` 仍调用 `./async/task/query`。

### O-10 TTS（`openai/controller/QwenTtsOpsController`、`ServerSpeakTtsOpsController`、`openai/tts/**`）

- **复用**：`QwenTtsProperties`、`QwenAudioTtsWebSocket`、`CommandTtsSpeaker`、`TermuxTtsSpeaker` 以及旧 TTS 控制器内部实现逻辑；
- **改造**：
    - 在 agent 包新增 `AgentTtsOpsController`（路径 `/ops/agent/tts/qwen/generate`、`/ops/agent/tts/server/speak`
      ），复制旧控制器的端点逻辑（解密/明文协议、响应结构完全一致），前端相对路径 `./tts/...` 自然命中；
    - 也可短期由前端请求 `../open-ai/tts/...`，但为了“完全替代 openai”应在 agent 包内实现；两种方式都需要在迁移清单中跟踪。

### O-11 属性配置（`OpenAiOpsProperties` / `OpenAiOptionsUtil`）

- **复用**：`OpenAiOpsProperties`（`ai.openai.vision.*`、`defaultEndpoint/dashscopeEndpoint` 等）与 `util/OpenAiOptionsUtil`
  （如用到），先复用避免配置迁移成本；
- **改造**：新增 `AgentOpsProperties`（前缀 `i2f.springboot.ops.agent` 或兼容 `ai.openai`
  ），在实现中优先读取自身配置、回退到 `OpenAiOpsProperties`；迁移完成后移除对 `OpenAiOpsProperties` 的引用，避免删除 openai
  包后编译失败。

### O-12 前端资源（`assets/ops/open-ai/**`）

- **复制复用**：
    - `index.css`、`role-config.json`、`roles/**`（角色
      md）、`js/markdown-mixins.js`、`js/markdown-setup.js`、`js/lang-editor-mixins.js`、`js/broadcast-mixins.js`、`js/index.js`（`presetBaseUrlList`）、`js/transfer-mixins.js`（`OpsSecureHelper`/`OpsSecureTransfer`
      加密链路）；
    - `../lib/**` 离线三方依赖与组件库（Vue2、ElementUI 等）继续通过相对路径引用，不引入任何 CDN。
- **改造**：
    - `js/store-data-mixins.js` 与 `index.html` 的 `getDataKey()`：`ops:open-ai-chat:data` → `ops:agent-chat:data`；
    - 路径：`../open-ai/...` → `../agent/...`（包括 `viewUploadDocument` 中 `../open-ai/tmp-file/inline`；全量 Grep
      检查 `open-ai` 字样）；
    - 请求体：增加 `sessionId`、`summaryNeedContinue`、`autoApprovalToolTags`；
    - `handleChunk`
      改造（多轮、`assistant_done`、`request_tool`、`action_approval_required`、`action_summary_done`、`action_run_status`、`[DONE]`
      收尾）；
    - 运行中插话改走 `./interject`；精简旧 `requestSessionContinue`/`interject` 轮次调度逻辑；
    - TTS/标签/模型/上传/下载/异步任务端点路径保持 `./...`（新后端提供对应端点）；
    - 保留 webjs 表单弹窗、总结归档、markdown 渲染、代码编辑、多会话/本地存储等 UI 逻辑。
- **不迁移**：旧前端针对“单步 ReAct”协议的逻辑（`toolCallsMap` 在 `[DONE]` 回放 `request_tool`
  、工具调用后自动 `requestSessionContinue` 等）。

### O-13 旧 ReAct 编排逻辑（`OpenAiOpsController.stream`）

- **整体由基座替代**，不再保留：
    - 模型 SSE 代理（`HttpRequest.doPost(url)` 转发 completion
      并逐行 `data:`）→ `HttpOpenAiStreamAiModel` + `HttpOpenAiModelStreamApi`；
    - 工具定义注入/LRU/回收/system 合并 → `HitlContextInjector` + `HitlHistoryCompactor`；
    - 工具执行（并行、超时、审批、预执行、限额、失败熔断）→ `HitlToolCallExecutor`；
    - 轮次循环 → `HitlAgent.runGenerateLoop`。
- **保留为适配层补齐**（写入 feature 的 B 系列跟踪）：系统提示注入、意图识别推荐、固定工具集合、特殊工具结果回传、sessionRecordsMap
  同步、usage 回显、多轮事件协议转换。

---

## 四、逐步替代 openai 包的路线

1. **阶段 0（当前）**：`agent` 模块与 `openai` 并存，独立开关（`i2f.springboot.ops.agent.enable`）；agent 代码允许引用 `openai`
   包类；前端独立入口 `/ops/agent/`。
2. **阶段 1（验证通过后）**：把 agent 引用的 openai 能力迁入 agent（或公共模块）：
    - DTO/常量/消息结构 → 复制到 `agent.data`（调整包名）；
    - 工具类 → 复制到 `agent.tool` 或保留在共享模块（与基座冲突的 RecycleTools 需明确归属）；
    - 异步任务/TTS/临时文件工具 → 复制到 `agent.support`；
    - 属性配置 → `AgentOpsProperties`；
    - 完成后 agent 包不再 import `i2f.springboot.ops.openai.*`。
3. **阶段 2（灰度）**：菜单入口切换到 agent（或隐藏 open-ai 菜单），观察期。
4. **阶段 3（下线）**：移除 `OpenAiOpsController`、`openai` 包、`assets/ops/open-ai`、相关配置项；更新 Ops 首页菜单与文档。
5. **前置条件/风险**：
    - 若届时基座已按 B 系列完成原生改造，可优先采用基座能力替代代理层适配；
    - 迁移 openai 工具/属性时需回归 `SessionRecordTools`、`TruthStoreTools`、`MemoryTools` 等对 `ToolCallContextHolder`
      的隐性依赖；
    - 前端 `localStorage` key 已独立（`ops:agent-chat:data`），下线旧页面不影响旧数据（可提示用户迁移或忽略）。

---

## 五、基座改造项回归/验证清单（未来改造时使用）

- [ ] B-01 动态模型：同一进程两会话并发不同 baseUrl/apiKey/model 不串话
- [ ] B-02 usage：流式最后一帧仅 usage 时仍能收到 `ECHO_USAGE` 且数值与 OpenAI 返回一致、不重复累加
- [ ] B-03 多模态：png/jpg/jpeg/webp/bmp 压缩后 data-url 可被模型识别；非图片附件文本正确
- [ ] B-04 系统提示注入：Truth/LoopEngineering/AgentsMarkdown/SessionRecord 等按条件注入且不重复、不污染历史；事件与旧协议一致
- [ ] B-05 意图推荐：LLM 意图识别与 embedding 推荐可切换，推荐结果进入 LRU 头部并回显事件
- [ ] B-06 工具后处理：返回 FileAttachMessage/AsyncTaskMessage 时模型可见结果文本、UI 收到对应事件与附件/任务列表
- [ ] B-07 自定义事件：新增事件类型可被上层订阅并回显
- [ ] B-08/B-09 工具过滤/固定工具：开关切换后暴露工具列表正确；固定工具不被 LRU 裁剪
- [ ] B-10 审批策略：与前端 `autoApprovalToolTags`/`enableFullAccess` 判定一致；拒绝原因回传模型与 UI
- [ ] B-11 扩展状态：sessionRecordsMap 等跨轮保留并可回传；持久化/重启恢复正确
- [ ] B-12 取消：`/cancel` 能立即终止阻塞读取并回到 `interrupted`；线程池无污染
- [ ] B-14 总结轮：手动/自动总结、needContinue、总结中工具审批、归档前后消息正确
- [ ] B-16 错误：模型异常/工具异常/流中断均有错误事件，前端可提示
- [ ] B-17 历史：关闭基座自动压缩与前端截断协同无重复裁剪
- [ ] B-18 多轮协议：事件顺序（delta → assistant → request_tool → echo_tool → tool → 下一轮 delta）稳定

---

## 六、基座变更核对记录（feature.md 最后提交 `de74eca89` 之后）

> 核对范围：`git log de74eca89..HEAD`，基座相关变更集中在 4 个 ai 提交；另有 4 个 ops mixed url path 提交由前端与过滤器自行适配。

| 提交                                                                        | 变更摘要                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        | agent 侧适配                                                                                                                                                                                                                                                                                                                                                                                                                          |
|---------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `b8baf8185` feat(ai): tools use hitl tools                                | 基座 `RecycleTools` 新增 `CONTEXT_KEY_RECYCLE_MAP`、`getRecycleMap()/setRecycleMap(Map)`，`ref_content` 改为读取该上下文键；`HitlHistoryCompactor.recycleHistory` 回收时写入同一上下文键；基座 `RagEmbeddingCache` 加 `@Data` 并统一；**删除** `ops.openai.rag.RagEmbeddingCache`、`ops.openai.tool.impl.RecycleTools`、`i2f.springboot.ai.tools.McpProviderTools`；`OpenAiOpsController` 改为复用基座类；`AiToolsAutoConfiguration` 默认注册 `DynamicToolLoaderTools`（`i2f.springboot.ai.tools.dynamic-tool-loader.enable`）与 `RecycleTools`（`i2f.springboot.ai.tools.recycle.enable`）两个 Bean                                                                   | `AgentChatService` 注入两个可选 Bean 并通过 `collectLocalToolBeans()` 传入 `AgentToolManagerWrapper`（未注册时包装器本地补齐）；`RecycleTools.setRecycleMap(recycleMap)` 从 `AgentChatService.buildRun` 迁移到 `AgentToolContextAdapter.begin`（驱动线程内注入与 `session.recycleMap` 同实例）；`AgentToolManagerWrapper` 注释清理旧 `McpProviderTools`/旧类过滤描述；源码无已删除类残留引用                                                                                                         |
| `960d3a520` feat(ai): default shared tool pool                            | `HitlAgent` 新增静态 `SHARED_TOOL_POOL`（`createPool(cpus*2+2, cpus*4+2, 512)`），默认 `toolPool` 即为该共享池                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             | `AgentChatService` 移除自有 `sharedToolPool`/`TOOL_POOL_QUEUE_SIZE`/`createToolPool()` 及其 shutdown，`createAgent` 不再显式 `setToolPool`                                                                                                                                                                                                                                                                                                    |
| `a79bcc2a7` feat(ai): session support user extensions params              | `HitlAgentSession` 新增 `extensions`（`Map<String,Object>`，参与快照序列化）与链式 `extension(key,value)`                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  | `AgentChatService.buildRun` 创建 session 后写入 `agent.sessionId`/`agent.action`/`agent.model`/`agent.sessionRecordsMap` 扩展键（常量 `SESSION_EXT_*`，不写入 apiKey）                                                                                                                                                                                                                                                                             |
| `4a0159e4d` feat(ai): support session model factory                       | 新增 `HitlModelFactory`（`AiModel create(HitlAgentSession session)`）；`HitlAgentContext` 新增 `modelFactory`；`HitlAgentSession` 新增 `transient cache`（不序列化）；`HitlModelInvoker` 通过 `effectAiModel(session, agent)` 每轮解析模型（工厂优先，返回 null 回退 `agent.getModel()`）                                                                                                                                                                                                                                                                                                                                                       | 当时以 `AgentModelFactory.createFactory(...)` + `session.cache` 适配；**随后被下方「工作区调整」取代**：`HitlModelFactory/modelFactory` 已移除，模型解析合并到 `HitlRuntimeContext`，agent 改用 `AgentModelFactory.create(req)` + 会话级委托上下文 `withModel(...)`，不再使用 `session.cache` 缓存模型                                                                                                                                                                                 |
| 本轮工作区调整（未提交）                                                              | 新增 `runtime` 包：`HitlRuntimeContext`（全部无参获取方法：`model/toolManager/ragWorker/skillsTools/jsonSerializer/toolPool/embeddingCache`）、`DefaultHitlRuntimeContext`、`DelegatingHitlRuntimeContext`（字段非空用本类，否则委托 parent，无 override 标志）；`HitlAgent` 字段收敛为 `runtimeContext` 并新增 `resolveRuntime(session)`（Session 优先回退 Agent 自身）；`HitlAgentSession` 新增 `transient runtimeContext`；删除 `HitlModelFactory` 与 `HitlAgentContext.modelFactory`；`HitlModelInvoker`/`HitlContextInjector`/`HitlToolCallExecutor`/`HitlHistoryCompactor` 改用 `resolveRuntime(session)`；`AiToolsAutoConfiguration` 注册默认 `HitlRuntimeContext` Bean | `AgentContextMapper` 移除 `setModelFactory`；`AgentChatService` 注入可选 `HitlRuntimeContext` Bean 作为 Agent 自身上下文，创建 Session 后以 `DelegatingHitlRuntimeContext(agent.getRuntimeContext())` 仅覆盖请求级 `toolManager`/`model`（及按需 `ragWorker`/`skillsTools`）并 `session.setRuntimeContext(...)`；`AgentModelFactory` 精简为 `create(req)`/`create(baseUrl,apiKey,model)`，删除 `createFactory`/`SESSION_CACHE_MODEL_KEY`/`session.cache` 缓存逻辑；不添加 `copy` |
| `1dcbd625e`/`d47cde508`/`446b262ff`/`cde1fb518` feat(ops): mixed url path | 新增 `MixedDecodeUrlPathFilter` 与 `/ops/api/{base64}` 转发；前端 `OpsSecureRouter.js` 统一请求拦截                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       | `AgentOpsController` 路径与端点未变，无需调整；agent 前端 `index.html` 已由上述提交适配 axios/sse 拦截器（已核对）                                                                                                                                                                                                                                                                                                                                                |

- 核对结论：仓库源码中已无对已删除类（`McpProviderTools`、`ops.openai.tool.impl.RecycleTools`、
  `ops.openai.rag.RagEmbeddingCache`）及已删除的 `HitlModelFactory`/`HitlAgentContext.modelFactory` 的引用
  （仅 `target/classes` 旧编译产物残留，重新编译后消失）。
- 后续基座演进建议：`HitlRuntimeContext.model()` 可考虑扩展为带上下文入参的模型解析 SPI；`RecycleTools.getRecycleMap()`
  默认空 HashMap 时注意与
  session.recycleMap 的同步边界（当前依赖 `HitlHistoryCompactor` 回收时写入、适配层驱动前注入同一实例）。
