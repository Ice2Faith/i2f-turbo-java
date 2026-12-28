# feature.md —— 基座能力适配 与 ops.ai 公共包复用方式

> 本文档记录 Agent 模块的两类关键设计：
> 1. **基座（`HitlAgent` / `i2f-ai-std` / `i2f-ai-rest-openai`）能力现状、缺口及在适配层的补齐方式**，并给出基座原生改造建议；
> 2. **`ops.ai` 公共包中共享能力的复用与改造方式**。
>
> `ops.ai`（`i2f.springboot.ops.ai`）为 `ops.agent` 与 `ops.openai` 的共享公共包，承载工具实现、异步任务、临时文件、
> TTS、属性配置等公共能力。当前 `ops/agent` 与 `ops/openai` 处于并行运行测试阶段，待 `ops/agent` 稳定后移除
> `ops/openai`；`ops.openai` 仅保留 OpenAI 兼容端点控制器与协议 DTO，不再新增共享能力。
>
> 适配层位于 `i2f.springboot.ops.agent`。ops agent 的消息与 DTO 采用基座 `AiMessage` 语义
> （`agent.data` 下的 `AiMessageVo`、`AiOperateDto`、`AiToolDefinitionDto`、
> `AiRequestToolMessage`、`AiEchoToolMessage` 等，`AiOperateDto` 继承 `ops.ai.data.BaseAiOperateDto`，
> 审批等协议类型直接使用基座 `HitlToolCallApproval`），
> 协议字段为 `text`、`thinking`、`toolCallRequestList`、`usage` 等，
> 不使用 `reasoning_content`、`tool_calls`、`tool_call_id` 等 OpenAI 协议字段。基座 `HitlAgent.drive` 的异常处理
> 识别中断状态（`isInterrupted(session)` 时置 `interrupted` 而非 `error`）。基座已落地插件机制
> （`HitlAgentPlugin`，详见基座 `hitl/docs/plugin.md`），ops 适配层当前仍通过旧 API 接入并由基座适配器转为插件，行为不变。
> 项目结构与流程见 [plan.md](./plan.md)，待办见 [todo.md](./todo.md)。

---

## 一、基座能力现状速览

> 基座已落地插件机制（`i2f.ai.std.agent.hitl.plugin` 包，详见基座 `hitl/docs/plugin.md`
> ）：引擎流程骨架固定，提示词注入（`PromptContributor`）、消息阶段钩子与编解码（`MessageLifecycleHook` / `MessageCodec`
> ）、历史压缩策略（`HistoryCompressPolicy` / `SummaryGenerator`）、模型调用（`ModelCallHook` / `ModelCallAround`
> ）、工具过滤与调用环绕（`ToolFilter` / `ToolContributor` / `ToolCallAround`）、审批策略（`ApprovalPolicy`
> ）均由声明式插件扩展。插件合并优先级（低 → 高）：内置插件 → 旧 API 适配器 →
> 容器 `HitlRuntimeContext.plugins()`（`ContextHitlRuntimeContext` 收集 `HitlAgentPlugin` Bean）→ Agent 级 → Session
> 级，同名按 `name()` 后者覆盖前者并移尾。
>
> ops 适配层当前未注册插件，仍通过旧 API 接入（`HitlPromptInjector`、`toolCallInterceptor`、`toolCallApprovalStrategy`
> ），由基座 `HitlLegacyAdapterPlugins`
> 适配为插件（`PromptInjectorPluginAdapter` / `ToolCallInterceptorPluginAdapter` / `ApprovalStrategyPluginAdapter`
> ），行为与改造前一致。注意：请求级差异不要写入共享 `HitlAgent` Bean 的 Agent 级插件，后续接入插件时请求级应使用 Session
> 级 `session.plugins(...)` / `addPlugin(...)`（transient，随请求丢弃）。

| 组件                                                                                   | 关键能力                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      | 关键限制                                                                                                                                                                                                                                                                           |
|--------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `HitlAgent`                                                                          | `createSession / append / appendMessage / resume / resolveApproval / complete`；单飞驱动 `routeLock`；内部 `runGenerateLoop` 自动完成多轮「推理 → 审批 → 工具执行 → 再推理」；运行期依赖收敛到 `runtimeContext`（`HitlRuntimeContext`，默认 `DefaultHitlRuntimeContext`，共享 `SHARED_TOOL_POOL`）；`resolveRuntime(session)` 解析顺序：Session 指定的上下文优先，否则 Agent 自身（为 null 时同步双检懒创建默认实现）；插件入口 `plugins(...)`/`addPlugin(...)`（Agent 级）、`injectContext`（兼容注入入口）、`applyHistoryCompress`（压缩引擎）；仅有 `getRuntimeContext/setRuntimeContext` 与 `resolveRuntime`                                                                                                                                                                                                                                                                                    | `assistant`/`toolList` 等为单一实例；请求级切换模型/工具等需通过会话级 `DelegatingHitlRuntimeContext` 覆盖并 `session.setRuntimeContext`；`agent.plugins(...)`/`addPlugin(...)` 写入共享 Agent 后对所有请求生效（请求级插件用 Session 级）；只在 drive 前由 `prefillToolCallContextHolder` 注入 `request/ctx/modelReq/session` 四个上下文键 |
| `HitlAgentContext`                                                                   | 开关：`enableMergeTopSystemMessage`、`enableTools`、`enableParallelToolCalls`、`enableAlignToolCallResultOrder`、`enableEchoRequestPayload`、`enableRecycleToolMessage/Argument` 及保留条数/最小长度、`enableLruTools`/`maxLruToolsCount`/`enableLruToolRecommend`/`lruToolRecommendCount`、`enableSkills`/`enableSkillRecommend`/`skillRecommendCount`、`enableRags`/`enablePositiveRag`/`positiveRagCount`、`enableTruncateHistory`/`maxHistoryCount`/`enableSummaryHistory`、`enableStructureResult`、`maxInferCount`/`maxToolCallCount`、`enableKeepHistoryList`（默认 `true`）、`toolCallInterceptor`、`interrupt`、`toolCallApprovalStrategy`、`custom`                                                                                                                                                             | 无按绑定类/开关过滤工具的内置插件（已有 `ToolFilter` 插件扩展点）；内置固定工具仅基座四类（可由 `ToolFilter.protectedToolNames` 追加保护名单）；无图片/多模态配置；无模型配置（模型由 `HitlRuntimeContext.model()` 提供）；额外系统提示由 Session 级 `HitlPromptInjector` 提供（经 `PromptInjectorPluginAdapter` 接入 `DYNAMIC_TURN` 槽位，见 B-04）                    |
| `HitlAgentSession`                                                                   | `sessionId`、`messageList`、`historyList`、`toolList`、`context`、`runStatus`(running/finish/limited/interrupted/error/approval/summary_done)、`errorMessage`、`pendingMessageList`、`currentInferCount`/`currentToolCallCount`、`lruToolNames`、`recycleMap`、`toolCallApprovalList`、`toolPreCalledResultList`、`structureResultTool/Result`、`toolCallCountMap`/`toolFailureCountMap`、`activeAction`、`eventSeq`；`extensions`（`Map<String,Object>` + 链式 `extension(key,value)`/`getExtension(key)`，参与快照序列化）；`cache`（`transient`，仅内存复用）；`runtimeContext`（`transient`，会话级覆盖）；运行时接线 `running/mutex/eventConsumers/promptInjector/pendingMessageActionMap/plugins/pluginPipeline/pluginPipelineDirty`（均 `transient`）；插件入口 `plugins(...)`/`addPlugin(...)`/`pluginRegistry()`；`onEvent/offEvent/fireEvent` | 无 cancel 标志；无 usage 汇总字段（usage 在 `message.assistant` 内）；`cache`/插件接线字段不持久化；`runtimeContext` 不序列化（恢复会话后回退 Agent 自身上下文），`plugins` 不序列化（恢复后回退空注册表）                                                                                                                                |
| `HitlRuntimeContext`（`runtime` 包）                                                    | 运行期依赖统一接口，全部为无参获取方法：`model()`、`toolManager()`、`ragWorker()`、`skillsTools()`、`jsonSerializer()`、`toolPool()`、`embeddingCache()`、`plugins()`（默认 `HitlPluginRegistry.EMPTY`）。`DefaultHitlRuntimeContext`（字段式默认实现：默认 `Json2Serializer`、`HitlAgent.SHARED_TOOL_POOL`，`embeddingCache` 为 null 时回退 `RagEmbeddingCache.sharedEmbeddingCache()`，`plugins` 默认空）；`ContextHitlRuntimeContext`（基于 `IContext.getBean(类型)` 解析依赖，jsonSerializer 未注册回退 `Json2Serializer`，embeddingCache 未注册回退共享单例；`plugins()` 收集容器中全部 `HitlAgentPlugin` Bean，`context` 为 null 返回空注册表）；`DelegatingHitlRuntimeContext(parent)`（委托包装器，非空字段优先，链式 `withModel/withToolManager/withRagWorker/withSkillsTools/withJsonSerializer/withToolPool/withEmbeddingCache/withPlugins`；`plugins()` 返回父与子按 `HitlPluginRegistry.merge` 合并视图）  | 默认实现 Bean 为共享单例，不应直接写入请求级依赖；委托包装器不支持显式覆盖为 `null`；`embeddingCache()` 无单独兜底方法，由默认实现内部回退共享单例                                                                                                                                                                                      |
| `HitlMessage`                                                                        | 类型 user/assistant/system/tool/summary；`toAiMessage/fromAiMessage/fromSummary(needContinue)/copy`                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          | summary 仅固定提示词；无 summary 专属标识字段                                                                                                                                                                                                                                                |
| `HitlAgentEventType`                                                                 | `ECHO_PROGRESS`、`ECHO_SYSTEM_INJECT`、`ECHO_SKILL`、`ECHO_DYNAMIC_TOOL`、`ECHO_LRU_TOOLS`、`DEFINITION_TOOL`、`REQUEST_TOOL`、`ECHO_TOOL`、`TOOL`、`ASSISTANT`、`ECHO_INTERJECT`、`ECHO_RECYCLE_MAP`、`ECHO_REQUEST_PAYLOAD`、`ECHO_ASSISTANT_DELTA`、`ECHO_ERROR`、`ECHO_USAGE`（预留未发射）、`ACTION_RUN_STATUS`、`ACTION_APPROVAL_REQUIRED`、`ACTION_SUMMARY_DONE`                                                                                                                                                                                                                                                                                                                                                                                                                                            | 缺少 `echo_usage` 实际发射，以及 `echo_truth_*`、`echo_loop_engineering`、`echo_session_records_map`、`echo_attach_files`、`echo_async_tasks` 等 ops 事件                                                                                                                                      |
| `HitlModelInvoker`                                                                   | 由 `HitlPluginInvoker.invokeModelWithPlugins` 编排：`resolveModel`（可由 `ModelCallHook` 路由）→ `beforeModel`（可改写请求并回写 `turn.modelReq`）→ `ECHO_REQUEST_PAYLOAD`（开启时）→ `ECHO_PROGRESS("模型推理中...")` → `ModelCallAround` 链（可重试/降级/短路，终点 `HitlModelInvoker`）→ `afterModel` 归约；内置调用：通过 `agent.resolveRuntime(session).model()` 获取模型，普通 `AiModel` 走 `generate`，`StreamAiModel` 走 `stream` 收集分片，对 `hasDeltaContent(text/thinking/toolCallRequestList 非空)` 的分片逐个发射 `ECHO_ASSISTANT_DELTA`（`onChunk` 钩子先于增量事件），最后 `StreamChunkMergeHelper.merge/fromChunk` 合并为 `AssistantMessage`（含 usage）                                                                                                                                                                                                                  | 仅含 `usage/finishReason` 的尾分片不发射增量事件；不发射 `ECHO_USAGE`；ops 未注册 `ModelCallHook` / `ModelCallAround`                                                                                                                                                                               |
| `HitlToolCallExecutor`                                                               | 并行/串行执行、超时占位、预执行跳过（`toolPreCalledResultList`）、结构化工具、审批拒绝、单工具限额/失败熔断、工具结果回填 `ToolMessage`、发射 `ECHO_TOOL/TOOL`；工具调用经 `HitlPluginInvoker.invokeToolCallAround` 的 `ToolCallAround` 责任链执行（终点 `ToolManager.callTool`），审批判定经 `ApprovalPolicy` 链                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  | 工具结果仅 `CharSequence` 直用否则 `jsonSerializer.serialize`，无内置返回类型后处理（可由 `ToolCallAround` 插件或控制面 `HitlToolCallInterceptor` 拦截）；拒绝文案 `call tool error! class java.lang.IllegalStateException: user reject tool execute` + 拒绝原因；不内置识别 `FileAttachMessage`/`AsyncTaskMessage`           |
| `HitlContextInjector`                                                                | 已收缩为兼容门面：保留静态工具方法（`isFixedTool`/`findLastStdMessage`/`findLastUserText`/`endsWithAny`），`inject` 委托 `agent.injectContext`；实际注入迁移到插件管线：外部系统提示（`session.promptInjector` 经 `PromptInjectorPluginAdapter` 在 `DYNAMIC_TURN` 槽位，最后装配、最靠近对话消息）、技能推荐（embedding）/技能清单、动态工具提示、主动 RAG 由内置 `PromptContributor` 按槽位正序拼装；工具由 `ToolContributor` + `ToolFilter`（内置 `LruToolFilter`）链生成并由引擎按保护名单恢复；发射 `ECHO_DYNAMIC_TOOL/ECHO_SKILL/ECHO_SYSTEM_INJECT/DEFINITION_TOOL`（`ECHO_LRU_TOOLS` 由 `HitlAgent.inferRound` 在工具调用完成、模型调用前一步发射 `session.lruToolNames` 拷贝，不在注入入口发射）                                                                                                                                                                                                                                     | 固定工具仅识别基座四类（`DynamicToolLoaderTools`/`SkillsTools`/`RagTools`/`RecycleTools`，可由 `ToolFilter.protectedToolNames` 追加保护名单）；无 LLM 意图识别工具推荐；无内置按绑定类/开关过滤工具（可用 `ToolFilter` 插件实现）                                                                                                    |
| `HitlHistoryCompactor`                                                               | 压缩兼容入口（`truncateOrCompressMessageList` 委托 `agent.applyHistoryCompress`）；截断/压缩决策由 `HistoryCompressPolicy` 插件（默认 `DefaultHistoryCompressPolicy`：保留 firstSystem/firstUser/lastUser/最后 assistant + summary）产出，引擎统一应用（配对修复 `trimHeadUnpairedToolCalls`、深拷贝归档 `historyList` 并逐个发射 `HISTORY_ARCHIVED`、发射 `HISTORY_COMPRESSED`）；工具消息/参数回收（`ref://`）并发射 `ECHO_RECYCLE_MAP`、合并置顶 system（`<system_scope>`）、总结结果识别 `resolvedSummaryResult`、回收时 `RecycleTools.setRecycleMap(recycleMap)` 写入工具上下文                                                                                                                                                                                                                                                                                                       | 内置仅默认压缩策略（可注册 `HistoryCompressPolicy` 替换/叠加）；summary 回合固定提示词（摘要生成可由 `SummaryGenerator` 插件替换）                                                                                                                                                                                   |
| `RecycleTools` / `RagEmbeddingCache` / `DynamicToolLoaderTools`                      | `RecycleTools`：`ref_content` 从 `ToolCallContextHolder` 读取回收映射（`CONTEXT_KEY_RECYCLE_MAP`）；`RagEmbeddingCache`：进程级共享 embedding 缓存（`sharedEmbeddingCache()`）；`DynamicToolLoaderTools`：委托 `ToolManager` 动态加载工具。`AiToolsAutoConfiguration` 注册 `DynamicToolLoaderTools`（`i2f.springboot.ai.tools.dynamic-tool-loader.enable`）与 `RecycleTools`（`i2f.springboot.ai.tools.recycle.enable`）两个 Bean                                                                                                                                                                                                                                                                                                                                                                                                  | 工具类统一归属基座 `i2f.ai.std.agent.hitl.tools`，ops 侧直接使用基座类                                                                                                                                                                                                                           |
| `AiAgentAutoConfiguration`                                                           | 类级条件 `i2f.springboot.ai.agent.enable:true`，注册：`IJsonSerializer`（`i2f.springboot.ai.json-serializer.enable:true`，缺省 `JacksonJsonSerializer`）、`JsonSchemaAnnotationResolver`、`AiAgent`、`HitlRuntimeContext`（`i2f.springboot.ai.agent.runtime-context.enable:true`，缺省 `ContextHitlRuntimeContext`）、`HitlAgent`（`i2f.springboot.ai.agent.hitl.enable:true`，挂载可选的 `HitlRuntimeContext` Bean，缺省新建 `ContextHitlRuntimeContext`）；`ContextHitlRuntimeContext.plugins()` 收集容器中全部 `HitlAgentPlugin` Bean                                                                                                                                                                                                                                                                                             | `@ConditionalOnMissingBean` 语义：业务可注册同类型 Bean 覆盖                                                                                                                                                                                                                                |
| `HttpOpenAiStreamAiModel`                                                            | `stream(AiRequest, consumer)`：构造 `OpenAiCompletionReqDto`（`stream=true`，`completionSse` 强制注入 `include_usage`；`tools` 由 `OpenAiToolsDefinition(jsonSchema)` 生成；`messages` 由 `OpenAiMessageHelper.toOpenAiMessages` 生成）；逐 `data:` 行解析为 `OpenAiCompletionChunkRespDto`；转为 `AssistantMessageChunk`（text/thinking/finishReason/toolCallRequestList/usage），结束 `Reference.finish()`                                                                                                                                                                                                                                                                                                                                                                                                              | 不支持 temperature 等额外请求参数；依赖 `AiFile.url` 已是 data-url/URL；无压缩/读取本地文件；无取消/关闭连接 API                                                                                                                                                                                                |
| `HttpOpenAiModelStreamApi`                                                           | `completionSse` 强制 `stream=true` + `include_usage`；移除 null/空集合/空 Map 字段；Bearer apiKey；解析 `data:` 跳过 `[DONE]`                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              | 同步阻塞 `BufferedReader.readLine()`，线程 interrupt 不能立即打断 IO；无显式取消/超时                                                                                                                                                                                                               |
| `OpenAiMessageHelper`（`i2f-ai-rest-openai`）                                          | Ai 消息 → OpenAI 消息：`UserMessage` 文本；`UserMessage.files` → `OpenAiRichUserMessage`（图片后缀转 `OpenAiUserContentImageUrl(url)` 并写入 `fileList`，`fileList` 以 `<upload_files>` JSON 追加文本）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           | 文本追加拼接存在对象 `toString()` 缺陷；非图片文件在 `toOpenAiUserMessage` 中被忽略；无本地文件读取与压缩                                                                                                                                                                                                        |
| `AnyTagAllowHitlToolCallApprovalStrategy` / `FullAccessHitlToolCallApprovalStrategy` | 前者任一标签命中 allowTags 即免审批，无 def/tags 时必须审批；后者全部免审批；审批判定优先走插件管线 `ApprovalPolicy` 链（任意策略 `needApproval(...)` 为 true 即需审批，只能收紧），旧策略由 `ApprovalStrategyPluginAdapter` 适配进链                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      | `AnyTagAllow` 与 ops 前端判定语义不同（见 B-10）；控制面 `toolCallApprovalStrategy` 仅在管线无启用策略时回退                                                                                                                                                                                               |
| `HitlAgentSessionStore` / `DefaultHitlAgentSessionStore`                             | 会话快照存储接口与默认文件系统实现                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         | ops 未接入服务端会话存储；`context` 含不可序列化策略对象，插件接线字段（`plugins`/`pluginPipeline`/`pluginPipelineDirty`）与 `promptInjector` 等均 `transient` 不序列化                                                                                                                                             |

---

## 二、基座能力适配项（逐项）

> 每项包含「现状/缺口」「影响的 ops 能力」「适配层落地方式」「基座原生改造建议」。
> 优先级：P0=必须适配；P1=尽量适配/可降级；P2=后续演进。

### B-01 每请求会话与请求级模型、工具、共享依赖【P0】

- **现状/缺口**：`HitlAgent` 运行期依赖由 `HitlRuntimeContext` 统一提供（含 `plugins()` 插件注册表，默认
  `HitlPluginRegistry.EMPTY`）；`AiAgentAutoConfiguration` 注册的 `HitlAgent`
  与 `ContextHitlRuntimeContext` 为共享单例，不能直接写入请求级依赖；`DefaultHitlRuntimeContext` 默认使用
  `Json2Serializer`、`HitlAgent.SHARED_TOOL_POOL`，`embeddingCache` 为空时回退 `RagEmbeddingCache.sharedEmbeddingCache()`，
  `plugins` 默认空；`ContextHitlRuntimeContext.plugins()` 收集容器中全部 `HitlAgentPlugin` Bean。
- **影响的 ops 能力**：前端每轮可切换模型与端点（`meta.baseUrl/apiKey`、`completion.model`）；多会话并行；工具线程池与
  embedding 缓存跨请求共享。
- **适配层落地**：
    - `AgentContextMapper` 不设置模型配置，仅映射控制面开关/限额/策略；
  - `AgentChatService.createAgent()`：直接复用容器中已注册的 `HitlAgent` Bean（`AiAgentAutoConfiguration` 注册并挂载
    `HitlRuntimeContext` Bean）；Bean 缺失时抛 `IllegalStateException`
    提示开启 `i2f.springboot.ai.agent.hitl.enable=true`，
    不新建兜底实例；**不写入共享 Bean**；
      - `AgentChatService.buildSessionRuntime(agent, toolWrapper, req)`：以
        `new DelegatingHitlRuntimeContext(agent.getRuntimeContext())` 包装自身上下文，依次
        `withToolManager(toolWrapper)`、`withModel(AgentModelFactory.create(req))`、`withRagWorker(ragWorker)`、
        `withSkillsTools(skillsTools)`，并 `session.setRuntimeContext(...)`；请求结束随 Session 丢弃；不覆盖
        `plugins`（继承容器与 Agent 级插件；如需请求级插件可追加 `withPlugins(...)` 或 `session.addPlugin(...)`，
        均为 transient、随请求丢弃，详见基座 `hitl/docs/plugin.md`）；
  - `AgentModelFactory` 提供 `create(req)` / `create(baseUrl, apiKey, model)`，构建基座 `HttpOpenAiStreamAiModel`
    （独立 `HttpOpenAiModelStreamApi`，消息转换由 `OpenAiMessageHelper` 完成，见 O-05），不使用 `session.cache`；
      - 工具线程池复用基座 `HitlAgent.SHARED_TOOL_POOL`（`cpus*2+2` / `cpus*4+2` / 队列 512 / `CallerRunsPolicy`），适配层
        不显式设置 `toolPool`；`embeddingCache` 不显式设置，由默认实现回退共享单例；
      - 每次 `/stream` 仅注册临时 `AgentActiveRun`，请求结束 finally 注销；
      - 审批回填：全量消息为种子（末尾 `assistant(toolCallRequestList)`）+ 重建
        Session + `agent.resolveApproval(session, approvals)`；
        webjs 预执行：预置 `session.toolPreCalledResultList` 后 `resume`。
- **基座原生改造建议**：
    - `model()` 可扩展为带上下文入参的模型解析 SPI，支持按模型配置缓存/关闭；
    - 可提供不可变式 `withXxx` 或 Builder 统一装配运行期上下文。

### B-02 使用量统计与 `ECHO_USAGE`【P0】

- **现状/缺口**：基座 `ECHO_USAGE` 事件当前不发射（`AssistantMessage` / `AssistantMessageChunk` 已有 `usage` 字段）；
  `HitlModelInvoker.streamInvoke` 只对 `hasDeltaContent` 分片发射 `ECHO_ASSISTANT_DELTA`，OpenAI 通常在最后一个
  `content=null` 的分片返回 usage，因此仅含 usage 的分片不会产生增量事件；合并后的 `AssistantMessage.usage` 有值但
  基座不发事件。
- **影响的 ops 能力**：前端 `incrUsage`、`echo_usage` 统计、会话总用量。
- **适配层落地**：
    - `AgentEventBridge` 在 `ECHO_ASSISTANT_DELTA` 转换时，若 chunk 携带有效 usage，则放入 chunk 的 `usage` 字段并标记
      本轮已发；
    - 收到 `ASSISTANT` 事件时，若本轮尚未发 usage 且 `AssistantMessage.usage` 有效，先将 usage 转换为
      基座 `AiUsage`（`{inputTokens, outputTokens, totalTokens}`）发送 `echo_usage`，再发送 `assistant_done`；
    - 二选一机制保证同一轮不会同时通过 chunk 与 `echo_usage` 重复累加。
- **基座原生改造建议**：
    - `HitlModelInvoker.streamInvoke` 对 `hasUsage(chunk)` 的分片发射 `ECHO_USAGE`（data=`AiUsage`）；
    - 明确增量 usage 与最终累计 usage 的发射约定，并在注释与文档中说明该事件的发射时机；
    - `StreamChunkMergeHelper` 已累加 usage，可直接复用。

### B-03 多模态/视觉图片与附件处理【P0】

- **现状/缺口**：`HttpOpenAiStreamAiModel` 依赖 `OpenAiMessageHelper.toOpenAiMessages`，`UserMessage.files` 需要
  `AiFile.url` 已是模型可访问的 URL / base64 data-url；基座无本地临时文件读取、图片压缩、文本附件解析能力。
- **影响的 ops 能力**：`enableVisionImage`、`OpenAiOpsProperties.vision`（默认 256KB/960px）、上传临时文件
  （`TmpFileTools`）、图片压缩 `ImageCompressor.compressImage` + `imageFileToBase64DataUrl`、附件清单 `<upload_files>`。
- **适配层落地**：
    - `AgentMessageConverter.convertUserMessage`：
        - 遍历消息项 `attachFiles`（`TmpFileTools.UploadTmpFileMetadata`），生成 `filesList`（`metadata.toMap()`）；
        - `enableVisionImage=true` 时对图片后缀（`.png/.jpg/.jpeg/.webp/.bmp`）读取临时文件 → 压缩输出
          `compress.jpg`（输出文件已存在则复用，`quality < 0` 使用原图）→ base64 data-url → 写入
          `UserMessage.files`（`AiFile`），并在对应 `filesList` 项写入 `imageIndex` 以对应图文位置；
        - 向用户文本追加 `\n\n<upload_files>\n{prettyJson(filesList)}\n</upload_files>`；
        - 存在附件时置 `hasAttachFiles=true`（用于固定工具集合）；
  - 阈值来自注入的 `OpenAiOpsProperties`（位于 `i2f.springboot.ops.ai.properties`，配置前缀 `ai.openai`，由 agent 与
    openai 共用；后续可新增 `AgentOpsProperties`）。
- **基座原生改造建议**：
    - 定义 `AiFileResolver` / `AiContentLoader` SPI：在校验转换前解析 `AiFile`（返回 data-url/字节/文本），并支持
      `vision` 配置（`imageMaxSizeKb`、`imageMaxDimension`、是否压缩）；
    - 将压缩器抽象为可选依赖（基座不强制依赖图像模块）。

### B-04 系统提示注入扩展点（Truth / Memories / LoopEngineering / AgentsMarkdown / SessionRecord）【P0】

- **现状/缺口**：基座已提供 `HitlPromptInjector` 扩展点（Session 级 `promptInjector`，经插件管线
  `PromptInjectorPluginAdapter`（order=`Integer.MAX_VALUE`）适配为 `DYNAMIC_TURN` 槽位的 `PromptContributor`，
  返回 `List<String>` 按序前置注入为 `SystemMessage` 并正序逐段发射 `ECHO_SYSTEM_INJECT`，不写入 Session 历史；
  位于内置技能/工具/RAG 提示词之后、
  更靠近对话消息以命中 KV Cache）；基座不提供 ops 所需的多类提示词条件与事件细分，ops 需按条件注入多类系统提示并回显
  对应细分事件，条件为“最后一条标准消息为 user/system，或 30% 概率随机”。ops 仅使用旧 API `session.promptInjector`，
  由适配器接入，未注册自定义 `PromptContributor` 插件。
- **影响的 ops 能力**：Truth（`enableTruth` + `truthContent`，加 `# 关键事实\n\n` 前缀）、
  `TruthStoreTools.convertSystemPrompt`、`LoopEngineeringTools.convertSystemPrompt`、
  `AgentsPrompt.getAgentsMarkdown`、`SessionRecordTools.getSystemPrompt`。
- **适配层落地**：`AgentPromptInjector implements HitlPromptInjector`（请求级实例经 `session.promptInjector(...)` 挂接）：
    - 构造函数接收 `req` 与 `needInject`；`AgentChatService` 通过 `promptInjector.needInjectSystemPrompt(seedMessages)`
      计算一次（最后一条标准消息为空或为 user/system 时为 true，否则 30% 概率为 true），再
      `session.promptInjector(promptInjector.forRequest(req, needInjectSystemPrompt))`；
    - 基座每轮推理前回调 `inject(session)`，返回 `List<String>` 写入本轮模型请求头部（不写入 Session 历史）；
    - 提示词载体直接使用 `AiMessageVo`（`List<AiMessageVo>` 懒缓存）：`buildPrompts()` 按模型请求头部顺序构建，
      每项通过 `AgentMessageConverter.buildSystemEventVo(eventType, new SystemMessage(content))` 生成带 `type` 与
      对应 `SystemMessage` 字段的 `AiMessageVo`；顺序与细分事件为：
        1. TruthStore 使用说明（`enableTruth && needInject`）→ `echo_truth_prompt`；
        2. LoopEngineering 指南（`enableLoopEngineering && needInject`）→ `echo_loop_engineering`；
        3. AgentsMarkdown（`enableAgentsMarkdown && needInject`，trim）→ `echo_system_inject`；
        4. Truth 关键事实内容（`enableTruth` 且 `truthContent` 非空，不受 `needInject` 控制，自动补
           `# 关键事实\n\n` 前缀）→ `echo_truth_content`；
        5. SessionRecord 指南（`enableTools` 且 `sessionRecordsMap` 非空，不受 `needInject` 控制）→ `echo_system_inject`；
  - 基座插件管线 `HitlPluginCoordinator.applyPromptContributors` 按提示词在模型请求头部的顺序（正序）逐段发射
    `ECHO_SYSTEM_INJECT`；`inject(session)` 按相同的正序发射顺序把 `AiMessageVo` 放入 `Queue<AiMessageVo>` 并写入
      `session.extension("agent.promptMessages", queue)`；
      - `AgentEventBridge.handleSystemInject` 收到 `ECHO_SYSTEM_INJECT` 时优先 `pollPromptMessage(text)`：
        队首 `AiMessageVo` 的 `SystemMessage.getText()` 与当前回显文本一致才消费并按其 `type`（细分事件类型）直接发送，
        否则按普通 `SystemMessage` 构造 `AiMessageVo` 发送；文本比对避免技能推荐/主动 RAG 等其他来源的
        `echo_system_inject` 误消费提示词载体；
  - 技能清单/技能推荐/主动 RAG/动态工具提示由基座内置 `PromptContributor`（`SkillListPromptContributor` /
    `SkillRecommendPromptContributor` / `PositiveRagPromptContributor` / `DynamicToolPromptContributor`）按槽位注入并
    发射 `ECHO_SKILL` / `ECHO_SYSTEM_INJECT` / `ECHO_DYNAMIC_TOOL`；桥接层用
    `AgentMessageConverter.buildSystemEventVo` 统一构造 `AiMessageVo` 透传；动态工具提示要求
    `enableTools && enableLruTools`，技能注入要求 `enableSkills && enableTools`，事件协议一致。
- **基座原生改造建议**：
    - `HitlPromptInjector`
      支持按项返回细分事件类型与插入位置（如 `PromptItem{eventType, content, position, conditionKey}`），
      由基座提示词管线统一写入模型请求并按项发射事件（不写 Session 历史）；
    - 支持按 key 去重与条件回调；内建 Truth/Memory/LoopEngineering/AgentsMarkdown 默认注入器。

### B-05 意图识别工具推荐（LLM Intent）【P1】

- **现状/缺口**：基座工具推荐已迁移到 `LruToolFilter`（`builtin:tool:lru-filter`，`ToolFilter` 插件，order 1000，
  enabled=`enableTools && enableLruTools`），仅使用 embedding 相似度（`RagEmbeddingCache` + `InMemoryRagEmbeddingStore`；
  保留 `max(3, maxLruToolsCount*0.25)` 个头部 LRU 名并回写 `session.lruToolNames`）；`ToolFilter` 插件扩展点已开放
  （可插入自定义推荐策略），但无内置 LLM 意图识别推荐（`AgentTools.intent_recognize` +
  `IToolIntent/ToolIntentHelper`），无 `echo_tool_intent_recommend` 事件与推荐 usage 回显。
- **影响的 ops 能力**：`enableToolRecommendByIntentRecognize=true` 时的工具推荐与相关事件。
- **适配层落地**：
    - `AgentContextMapper` 将 `enableToolRecommendByIntentRecognize` 映射为
      `enableLruToolRecommend` 与 `enableSkillRecommend`（基座 embedding 语义推荐），推荐个数固定 5；
  - 意图识别推荐未启用，前端可依据基座模型调用前回显的 `echo_lru_tools` 展示推荐结果。
- **基座原生改造建议**：
    - 提供 `ToolFilter` 形式的推荐策略插件 SPI：返回推荐工具名、系统提示内容、usage 与事件数据，支持多策略组合；
    - 头部保留（`MIN_LRU_KEEP_HEAD_COUNT`/`LRU_KEEP_HEAD_RATIO`）与截断算法可配置，并发射推荐事件。

### B-06 工具结果后处理（FileAttachMessage / AsyncTaskMessage / 特殊返回）【P0】

- **现状/缺口**：`HitlToolCallExecutor` 仅做 `CharSequence → String`，否则 JSON 序列化；无 `FileAttachMessage`、
  `AsyncTaskMessage` 识别与事件回传；工具执行已提供 `ToolCallAround` 环绕链（`HitlPluginInvoker.invokeToolCallAround`）
  与控制面 `HitlToolCallInterceptor` 拦截点，无内置结果后处理插件。
- **影响的 ops 能力**：工具输出文件（`echo_attach_files` + 面向模型的附件消息）、异步任务（`echo_async_tasks`）。
- **适配层落地**：
    - `AgentToolResultInterceptor`（基座 `HitlToolCallInterceptor`，经 `ctx.setToolCallInterceptor(...)` 挂接；基座通过
      `ToolCallInterceptorPluginAdapter`（order=`Integer.MAX_VALUE`）将其接入 `ToolCallAround` 链最内层，前置审批判定不可绕过）
      检查工具返回值类型：
        - `TmpFileTools.FileAttachMessage`：收集到 `AgentActiveRun.toolFileMessages`，返回其 `getContent()` 作为工具结果文本；
        - `AsyncTaskMessage`：收集到 `AgentActiveRun.asyncTaskMessages`，返回其 `getContent()` 作为工具结果文本；
        - 其他返回值原样透传；
    - 驱动结束收尾 `AgentToolContextAdapter.finishEcho(run)` 统一发送：
        - `echo_attach_files`（面向用户：
          `AiMessageVo{type:"echo_attach_files", echo_attach_files:SystemMessage("tool response files"), attachFiles}`）；
        - 面向模型：`AiMessageVo{type:"user", user:UserMessage("here is tool returns files"), attachFiles}`；
        - `echo_async_tasks`（
          `AiMessageVo{type:"echo_async_tasks", echo_async_tasks:SystemMessage("tool response async tasks"), asyncTasks}`）；
    - 工具异常文案由基座统一为 `call tool error! {class}: {msg}`。
- **基座原生改造建议**：
    - 在 `ToolCallAround` 链内提供内置后处理插件（可修改工具结果内容并携带需发射事件、追加会话消息）；
    - 事件类型增加附件/异步任务对应常量。

### B-07 自定义事件类型与事件发射公开化【P1】

- **现状/缺口**：`HitlEventEmitter` 位于 `internal` 包；`HitlAgentEventType` 只有固定常量；ops 需要的若干事件类型不在基座中。
- **适配层落地**：
    - `AgentEventBridge` 只消费基座事件并映射；适配层在驱动线程内直接使用 `SseSecureWriter` 发送额外事件
      （`echo_truth_content`、`echo_truth_prompt`、`echo_loop_engineering`、`echo_session_records_map`、`echo_truth_sync`、
      `echo_attach_files`、`echo_async_tasks`）；
  - `AgentEventTypes` 汇总前端协议事件类型常量，涵盖 `echo_*` 系列、`request_tool`、`definition_tool`、`assistant`、
    `assistant_done`、`user`、`system`、`tool`、`action_approval_required`、`action_summary_done`、`action_run_status`、
    `echo_error`、`SSE_DONE` 等；与基座 `HitlAgentEventType` 同值的事件名直接引用基座常量，不单独写字面值，
    仅 ops 专有事件保留本地字面值。
- **基座原生改造建议**：
    - 将 `HitlEventEmitter.emit` 公开为稳定 API（或 `HitlAgentSession.emit(type, data)`）；
    - 在 `HitlAgentEventType` 中补充常用事件常量，统一事件 data 结构约定与文档。

### B-08 工具过滤（按绑定类/标签/开关）【P0】

- **现状/缺口**：基座已提供 `ToolFilter` 插件扩展点（`applyToolStage`：工具来源为 `runtime.toolManager().listTools()` +
  `ToolContributor`，按序归约 `ToolFilter` 链后按保护名单恢复），内置仅 `LruToolFilter`（LRU 裁剪 + embedding 推荐），
  没有按绑定类/开关排除工具的内置过滤器。
- **影响的 ops 能力**：按开关过滤绑定类工具（`MemoryTools`/`TruthStoreTools`/`SkillsTools`/`RagTools`/
  `DynamicToolLoaderTools`/`RecycleTools`）。
- **适配层落地**：
    - `AgentToolManagerWrapper implements ToolManager` 重写 `listTools()`：合并本地工具（仅复用基座
      `AiToolsAutoConfiguration` 注入的 `DynamicToolLoaderTools`/`RecycleTools` Bean，不本地创建兜底实例）与委托
      `ToolManager` 工具（本地优先，委托工具 `putIfAbsent`），再按 `bindClass` 与请求开关过滤；
  - 被过滤的工具不进入基座插件工具阶段（`applyToolStage` / `LruToolFilter`），`DEFINITION_TOOL` 与暴露列表保持一致。
- **基座原生改造建议**：
    - 提供内置过滤 `ToolFilter` 插件，或 `HitlAgentContext` 增加 `excludeBindClasses/toolNameFilter`；
    - `applyToolStage` 在 LRU 之前应用该过滤（`ToolFilter` 已支持按序归约）。

### B-09 固定工具集合（不被 LRU 裁剪）【P0】

- **现状/缺口**：基座 `HitlContextInjector.isFixedTool` 只识别 `DynamicToolLoaderTools`、`SkillsTools`、`RagTools`、
  `RecycleTools`（按对应开关）；基座已有 `ToolFilter.protectedToolNames` 保护名单与 `LruToolFilter` 头部固定工具保底追加
  （`applyToolStage` 在 filter 归约后恢复保护工具追加尾部），但 ops 其余固定工具 `SessionRecordTools`、
  `TmpFileTools(hasAttachFiles)`、`TruthStoreTools(enableTruth)`、`MemoryTools(enableMemories)`、
  `LoopEngineeringTools(enableLoopEngineering)` 不在内置四类中，且固定工具不占 LRU 名额。
- **适配层落地**：
    - `AgentToolManagerWrapper.collectFixedToolNames(req, hasAttachFiles, tools)` 按 `name.contains(checkName)` 匹配分组：
        - 无条件：`DynamicToolLoaderTools`、`SessionRecordTools`；
        - `hasAttachFiles`：`TmpFileTools`；
        - `enableTruth`：`TruthStoreTools`；
        - `enableMemories`：`MemoryTools`；
        - `enableRecycleToolMessage || enableRecycleToolArgument`：`RecycleTools`；
        - `enableLoopEngineering`：`LoopEngineeringTools`；
    - 固定工具名前置写入 `session.lruToolNames`（去重），并把 `ctx.maxLruToolsCount` 设为
      `前端 lruToolMaxSize（默认 20）+ 固定工具数`，保证不被名额截断。
- **基座原生改造建议**：
    - 提供配置固定工具的内置 `ToolFilter` 保护名单插件（或 `HitlAgentContext` 增加 `fixedToolNames` /
      `fixedToolNameSuffixes` / `fixedToolBindClasses` / `fixedToolPredicate`）；
    - `isFixedTool` 在内置匹配之外检查以上配置，固定工具不占 `maxLruToolsCount` 名额。

### B-10 审批策略与前端语义对齐【P0】

- **现状/缺口**：基座默认策略 `AnyTagAllowHitlToolCallApprovalStrategy(singletonList("auto"))` 为“任一标签命中即免审批”；
  基座审批判定已优先走插件管线 `ApprovalPolicy` 链（任意策略 `needApproval(...)` 为 true 即需审批、只能收紧；无启用策略时回退
  `ctx.toolCallApprovalStrategy` 再回退默认策略），旧策略经 `ApprovalStrategyPluginAdapter`（order 0）适配；
  ops 前端语义为：`enableFullAccess` 全免；`auto` 命中自动审批标签免；否则 `definition.tags` 必须全部包含在自动审批
  标签中才免；无 definition 或 tags 为空需审批。
- **适配层落地**：
    - `AgentApprovalStrategy implements HitlToolCallApprovalStrategy` 按上述 4 条规则实现（`auto` 判定使用
      `AiTags.AUTO_VALUE`）；
  - 放入 `HitlAgentContext.toolCallApprovalStrategy`，由 `ApprovalStrategyPluginAdapter` 适配进 `ApprovalPolicy` 链
    （`enableFullAccess=true` 时为 `FullAccessHitlToolCallApprovalStrategy`，全部免审批）；
  - 审批门（`HitlPluginInvoker.onToolCallsApproval`）先以新列表重置审批表，按 `toolManager.listTools()` 建立工具定义映射后
    逐个判定，并为本轮每个 toolCall 预置 `HitlToolCallApproval{id, reject=需审批, rejectReason=null}`（默认需审批），
    再由 `ApprovalPolicy` 链判定放行；
  - `ACTION_APPROVAL_REQUIRED` 转为前端 `action_approval_required`：`{type, toolCalls, approvals}`，其中 toolCalls
    为 `ToolCallRequest`（copy），approvals 为基座 `HitlToolCallApproval{id, reject, rejectReason}`（copy，工具名由前端
    通过 toolCalls 按 id 匹配获取）；
  - 用户审批结果 `toolApprovalList`（`HitlToolCallApproval`）直接传入 `agent.resolveApproval(session, approvals)`；
    拒绝项由基座生成拒绝文案写入 `ToolMessage`。
- **基座原生改造建议**：
    - 提供按 tags 模式（any/all）的内置 `ApprovalPolicy` 插件，或 `HitlAgentContext` 增加 `autoApprovalTags` /
      `approvalMode` 及等价策略工厂；
    - `ACTION_APPROVAL_REQUIRED` 的 toolCall 附带 definition 摘要（name/description/tags/bindClass）；
    - 明确审批拒绝原因在 `ToolMessage` 中的格式约定。

### B-11 会话扩展状态（sessionRecordsMap / toolPreCalledResultList / asyncTasks / attachments / truth 等）【P0】

- **现状/缺口**：`HitlAgentSession` 提供 `extensions`（`Map<String,Object>`，参与快照序列化）与链式
  `extension(String key, Object value)`，并提供 `transient cache`（不参与序列化）。
- **适配层落地**：
    - 请求级扩展状态保存在本次请求的 `AgentActiveRun`（`req`、`hasAttachFiles`、`toolFileMessages`、
      `asyncTaskMessages`、`sessionRecordsMap`、插话映射 `IdentityHashMap<HitlMessage, AiMessageVo>`），**不跨请求保留**；
    - 创建 Session 后写入扩展键：`agent.sessionId`、`agent.action`、`agent.model`、`agent.sessionRecordsMap`
      （与会话记录映射共享同一实例）；提示词注入时写入 `agent.promptMessages`（`Queue<AiMessageVo>` 载体队列）；
      **不写入 apiKey 等敏感信息**；
    - `AgentToolContextAdapter.begin` 将扩展状态写入 `ToolCallContextHolder` 供 `SessionRecordTools`/`WebjsTools`/
      `MemoryTools` 等工具读取，收尾清理（并复位线程中断状态）；
    - 收尾发送 `echo_session_records_map` 回传会话记录变化；
  - `toolPreCalledResultList` 直接使用基座 `HitlToolPreCalledResult{id, content}`
    ，透传写入 `session.toolPreCalledResultList`；
      - `recycleMap`/`lruToolNames` 同步到新建 `HitlAgentSession` 对应字段。
- **基座原生改造建议**：
    - `extensions` 提供 `getExtension(key, default)` 等按类型读取便捷方法；
    - 接入 `HitlAgentSessionStore` 时保持 `extensions` 可序列化、`cache` 为 transient。

### B-12 协作式取消 / 中断【P1】

- **现状/缺口**：基座 `runGenerateLoop` 检查 `Thread.currentThread().isInterrupted()` 与 `ctx.isInterrupt()` 等中断开关；
  `HttpOpenAiModelStreamApi.completionSse` 同步阻塞读取 `BufferedReader.readLine()`，线程 interrupt 不能保证立即打断
  底层 IO 阻塞；工具等待 `HitlToolCallExecutor` 使用 `latch.await(...)`，可响应线程 interrupt（抛 `InterruptedException`
  后重新置中断标记并抛 `IllegalStateException("thread interrupted!")`）；无 `cancel(session)` API。
- **适配层落地**：
    - `/stream` 驱动放到 `driverPool`，运行期 `AgentActiveRun` 在注册前调用 `bindDriverThread(Thread.currentThread())`
      绑定驱动线程，结束时 `unbindDriverThread(...)`；
    - `/cancel`：`AgentActiveRunRegistry.cancel(sessionId)` → `AgentActiveRun.cancel()` 先 `ctx.setInterrupt(true)`，
      再在同步块内对 `driverThread.interrupt()`，同时覆盖控制面检查点与阻塞点（如工具等待）；
    - 基座 `HitlAgent.drive` 的异常处理先判断 `isInterrupted(session)`（当前线程中断标记或 `ctx.isInterrupt()`），
      命中则置 `interrupted` 状态并仅发 `ACTION_RUN_STATUS(interrupted)`，不标成 `error`；
    - 前端同时中止 SSE 请求；SSE 写失败时适配层停止写事件但不强制中断驱动，仅用户显式取消才 interrupt；
    - 驱动线程 finally 经 `AgentToolContextAdapter.clear()` 复位线程中断状态（`Thread.interrupted()`）并清理工具上下文，
      避免污染复用线程。
- **基座原生改造建议**：
    - `HitlAgentSession` 增加 `volatile boolean cancelRequested` 与 `cancel()` 方法，在循环中检查；
    - `StreamAiModel`/`HttpOpenAiModelStreamApi` 支持取消令牌并关闭底层连接；
    - `ACTION_RUN_STATUS` 区分 `interrupted` 与 `cancelled`。

### B-13 会话持久化与恢复【P2】

- **现状/缺口**：基座提供 `HitlAgentSessionStore` 与 `DefaultHitlAgentSessionStore`；`HitlAgentSession.context`
  可能包含不可序列化对象，运行接线字段为 transient（含 `promptInjector` / `plugins` / `pluginPipeline` /
  `pluginPipelineDirty`）。
- **适配层落地**：
    - **不使用服务端会话持久化**：每请求重建 Session，会话状态由前端 `localStorage` + 全量请求消息承载；
  - 审批暂停态不保留服务端实例：前端确认后以全量消息（末尾 `assistant(toolCallRequestList)`）+ `toolApprovalList` 发起新
      `/stream`，后端重建后 `resolveApproval`；
      - 仅运行中的请求在 `AgentActiveRunRegistry` 中临时登记，finally 注销。
- **基座原生改造建议**：
    - 为 `HitlAgentContext` 中不可序列化字段提供序列化适配/分离；
    - 提供会话快照序列化/反序列化工具（含 approval 状态恢复），便于 ops 后续接入 `HitlAgentSessionStore`。

### B-14 总结轮（summary-history）语义【P0】

- **现状/缺口**：基座提供 `HitlRequest.Action.summary`、`HitlMessage.fromSummary(needContinue)`（固定提示词）、
  `resolvedSummaryResult` 识别并置 `summary_done`、`ACTION_SUMMARY_DONE`；ops 前端采用 `action="summary-history"` +
  末尾固定总结提示 user 消息 + 本地归档。
- **适配层落地**：
    - 后端对 `action == "summary-history"` 不做基座 summary 语义转换：将全量消息（含末尾总结提示 user 消息）按普通
      `UserMessage` 种子驱动；
    - 不构造 `HitlMessage.fromSummary`、不设置 `HitlRequest.Action.summary`，不进入 `summary_done` 暂停，不产生
      `ACTION_SUMMARY_DONE`（桥接层仍保留转发该事件的分支）；
    - 总结轮忽略插话：`/interject` 返回 `summary history round does not accept interject!`；`/stream` 中的 `interject`
      字段同样不预置；
    - 总结输出作为普通 assistant（delta + `assistant_done`）；若总结过程触发审批，按普通审批流程跨请求重建续跑；
    - 前端归档使用 `options.action == 'summary-history'` 分支，`summaryNeedContinue` 仅前端用于追加 `continue` 消息。
- **基座原生改造建议**：
    - `summary` 动作支持自定义提示词模板（语言、needContinue 行为）或 `HitlSummaryOptions`；
    - `ACTION_SUMMARY_DONE` 携带摘要消息、usage、是否自动继续语义；
    - 提供摘要后归档事件/扩展字段，分离归档与运行历史。

### B-15 请求载荷回显（`ECHO_REQUEST_PAYLOAD`）格式差异【P2】

- **现状/缺口**：基座 `ECHO_REQUEST_PAYLOAD` 的 data 是内部 `AiRequest`；ops 前端 `echo_request_payload` 展示的是
  请求载荷对象（当前由适配层转换为基座消息语义 `{model, stream:true, messages, tools}` 的 Map）。
- **适配层落地**：`AgentEventBridge.handleRequestPayload` 将 `AiRequest` 经
  `AgentMessageConverter.toRequestPayload` 转换为 `{model, stream:true, messages, tools}` 的 Map 后发送
  （`messages` 为 `toMessageMap`
  输出：`type`/`text`/`thinking`/`finishReason`/`toolCallRequestList`/`files`/`id`/`request`）。
- **基座原生改造建议**：`ECHO_REQUEST_PAYLOAD` 支持由模型适配器提供“可展示载荷转换器”，或定义协议无关的请求描述对象。

### B-16 异常与错误事件【P1】

- **现状/缺口**：基座 `drive` 捕获异常后置 `runStatus=error`、`errorMessage`，并发射 `ECHO_ERROR`（data=String）；
  插件异常默认 fail-fast 包装为 `plugin [<name>] failed on <action>: ...`（`failOpen()=true` 时忽略），观察类钩子隔离异常
  并发射 `ECHO_ERROR`（内容 `plugin [<name>] error on action: 异常类全名: 消息`）。
- **适配层落地**：
    - `AgentEventBridge` 将 `ECHO_ERROR` 转为错误信封（`OpsSecureReturn.error(msg)`，code=500，无 `type`）；
    - `/stream` 驱动异常时由 `AgentChatService` 发送错误信封后结束流；
    - `writer.sendError` 在加密模式下先 `OpsTimeCounter.begin()`，避免共享线程池线程上 `OpsTimeCounter.end()` NPE。
- **基座原生改造建议**：统一异常事件结构（错误码、消息、异常类、是否可重试），所有失败分支（模型、工具、压缩）均保证发射。

### B-17 历史自动压缩/总结与前端归档的协作【P1】

- **现状/缺口**：基座 `enableSummaryHistory` 与内置压缩策略 `DefaultHistoryCompressPolicy`（`HistoryCompressPolicy` 插件，
  由引擎 `applyHistoryCompress` 统一应用）会自动截断/压缩历史；ops 前端也有
  `maxHistoryCount=50` 的本地截断与 `summary-history` 归档。两者同时开启会造成双重裁剪/总结。
- **适配层落地**：
    - `AgentContextMapper` 设置 `enableTruncateHistory=true`、`maxHistoryCount=50`（与前端本地截断一致）、
      `enableSummaryHistory=false`（总结由前端 action 驱动）、`enableKeepHistoryList=false`（每请求临时会话无需归档丢弃消息，
      关闭 `historyList` 归档以节省内存）；
    - 保留 `enableRecycleToolMessage/Argument` 等回收能力。
- **基座原生改造建议**：
    - `HitlAgentContext` 增加 `historyMode`（CLIENT_TRUNCATED / SERVER_SUMMARY）或明确关闭自动总结的开关；
  - 提供摘要历史与外部归档的边界事件。

### B-18 多轮驱动与前端单步交互模型的差异（架构级）【P0】

- **现状/缺口**：`ops.openai` 端点实现为“一次请求执行工具 + 单次推理”，由前端驱动 ReAct 循环（当前与
  `ops.agent` 并行运行测试，待 `ops.agent` 稳定后移除）；基座 `HitlAgent.append`
  内部 `runGenerateLoop` 自动完成多轮直到 `finish/approval/limited/interrupted/error`。
- **适配层落地**：
    - 保留基座完整多轮循环；每次 `/stream` 重建 Session 并以全量消息为种子驱动；
    - 事件流协议：
        - 每轮 `ASSISTANT` 发 `assistant_done` 供前端定稿当前助手消息并开启下一占位；
        - `REQUEST_TOOL` 直接发 `request_tool`（不依赖 `[DONE]` 本地回放）；
        - 仅 `ACTION_APPROVAL_REQUIRED`（审批暂停）会提前结束流，前端确认后以全量消息 + `toolApprovalList` 发起新的
          `/stream`；
        - 前端不执行“工具调用后自动续跑”逻辑，`[DONE]` 仅作收尾。
- **基座原生改造建议**：
    - `HitlAgentContext` 增加 `maxInferCountPerDrive` 或单步模式，并区分 `limited` 原因；
    - 提供 `ACTION_ROUND_DONE` 事件标识单次推理/工具轮结束。

### B-19 模型调用参数透传（可选）【P2】

- **现状/缺口**：`HttpOpenAiStreamAiModel` 构造 `OpenAiCompletionReqDto` 只设置 model/stream/tools/messages
  （ops 前端请求也仅使用这些字段）。
- **适配层落地**：无需处理。
- **基座原生改造建议**：如需支持 temperature/top_p/max_tokens/response_format，可在 `AiRequest` 增加参数 Map 并在
  `HttpOpenAiStreamAiModel` 透传。

### B-20 stream_options 与工具列表字段清理【已满足】

- `HttpOpenAiModelStreamApi.completionSse` 强制 `stream=true` + `stream_options={include_usage:true}`，并移除
  null/空集合/空 Map 字段；`HttpOpenAiStreamAiModel` 传入空 tools 会被清理。符合前端协议，无需额外处理。

---

## 三、ops.ai 公共包复用与改造方式（逐项）

> 原则：`ops.ai` 为 `ops.agent` 与 `ops.openai` 的共享公共包（工具、异步任务、临时文件、TTS、属性配置、公共数据基类与
> 工具上下文 util），能复用则复用；协议/上下文不匹配的通过适配层包装/桥接解决；`/stream` 的 ReAct 核心逻辑由基座承担。
> 当前 `ops/agent` 与 `ops/openai` 并行运行测试，待 `ops/agent` 稳定后丢弃 `ops/openai`；共享能力只保留在 `ops.ai`，
> 不再新增到 `ops.openai`。

### O-01 请求/响应 DTO（`agent.data/Ai*` 与 `ops.ai.data` 公共基类）

ops agent 的请求、响应与事件载体统一位于 `agent.data`，采用基座 `AiMessage` 语义；请求公共基类与元信息位于 `ops.ai.data`：

| 类                                                          | 说明                                                                                                                                                                                                                                                                                |
|------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `AiOperateDto` + `AgentOperateDto`（`agent.data`）           | `AiOperateDto extends BaseAiOperateDto`，承载 `completion`/`toolApprovalList`/`interject` 及各类开关、回收与映射字段，并实现 `extractModel()`（返回 `completion.getModel()`）；`AgentOperateDto extends AiOperateDto`，扩展 `sessionId`、`summaryNeedContinue`、`autoApprovalToolTags`                          |
| `BaseAiOperateDto` / `AiMeta`（`ops.ai.data`）               | `BaseAiOperateDto`（abstract）承载 `meta`、`enableFullAccess`、`truthContent` 与抽象方法 `extractModel()`，由 `AiOperateDto` 与 `OpenAiOperateDto` 共享；`AiMeta` 承载 `baseUrl`/`apiKey`；共享工具/配置（如 `OpenAiOptionsUtil.extractRequestAiOptions()`）通过 `BaseAiOperateDto` 读取 `meta` 与 `extractModel()` |
| `AiCompletionVo`                                           | 实际使用 `model`/`messages: List<AiMessageVo>`（工具由基座 `AiRequest.toolList` 提供）                                                                                                                                                                                                         |
| `AiMessageVo`                                              | 同时作为前端消息入参与事件载体，内部直接承载基座 `UserMessage`/`AssistantMessage`/`SystemMessage`/`ToolMessage`；`thinking` 由 `AssistantMessage.thinking` 携带                                                                                                                                               |
| `HitlToolCallApproval`（基座 `i2f.ai.std.agent.hitl.tool`）    | 请求字段 `toolApprovalList` 与审批事件 `approvals` 直接承载基座类型 `{id, reject, rejectReason}`，不再定义本地 DTO 与转换                                                                                                                                                                                    |
| `AiToolDefinitionDto`                                      | 由 `ToolDefinition` 转换：name/description/parameterNames/tags/bindClass（简单类名）/bindMethod（方法名）                                                                                                                                                                                        |
| `AiRequestToolMessage` / `AiEchoToolMessage`               | 工具调用请求/结果回显载体（见 O-03）                                                                                                                                                                                                                                                             |
| `HitlToolPreCalledResult`（基座 `i2f.ai.std.agent.hitl.tool`） | 请求字段 `toolPreCalledResultList` 直接承载基座类型，透传写入 `session.toolPreCalledResultList`，不再定义本地 DTO 与转换                                                                                                                                                                                     |
| `AgentEventTypes`                                          | 前端协议事件类型常量（见 O-02）                                                                                                                                                                                                                                                                |

### O-02 常量与事件类型（`AgentEventTypes`）

- `AgentEventTypes` 汇总 ops agent 前端协议所需的事件类型常量：与基座 `HitlAgentEventType` 同值的常量
  （`assistant`、`tool`、`echo_tool`、`request_tool`、`definition_tool`、`echo_skill`、`echo_lru_tools`、
  `echo_request_payload`、`echo_dynamic_tool`、`echo_recycle_map`、`echo_progress`、`echo_interject`、
  `echo_system_inject`、`echo_usage`、`action_approval_required`、`action_summary_done`、`action_run_status`、`echo_error`）
  直接引用 `HitlAgentEventType` 同名常量，不单独写字面值；ops 专有事件保留本地字面值：
  `echo_loop_engineering`、`echo_truth_prompt/content/sync`、`echo_session_records_map`、`echo_tool_intent_recommend`、
  `echo_attach_files`、`echo_async_tasks`、`system`、`user`、`assistant_done`、`ACTION_SUMMARY_HISTORY = "summary-history"`、
  `SSE_DONE = "[DONE]"`。

### O-03 工具结果消息结构（`AiEchoToolMessage` / `AiRequestToolMessage`）

- `AiEchoToolMessage`：`message`（`ToolMessage`）、`call`（`ToolCallRequest`）、`text` 为
  `call_id=...\nfunction_name=...\ncall_result=...`；
- `AiRequestToolMessage`：`call`（`ToolCallRequest`）、`text` 为
  `call_id=...\nfunction_name=...\narguments=...`；
- 由 `AgentEventBridge` 从基座 `HitlMessage(type=tool)` / `ToolCallRequest`（copy）构造，经 `AiMessageVo` 的
  `echo_tool` / `request_tool` 字段包装写出。

### O-04 `AgentOpsController` 职责划分

- **`AgentOpsController` 提供**：`getMenus`（title `Agent`、subTitle `基于 HitlAgent 的 Ai 对话工具`、icon
  `el-icon-cpu`、href `./agent/index.html`、group AI）、`/` 转发、`/models`、`/tmp-file/upload`、`/tmp-file/download`、
  `/tmp-file/inline`、`/tool/tags`、`/async/task/query`，并将 `/stream`、`/interject`、`/cancel` 委托给 `AgentChatService`；
  注入字段为 `OpsSecureTransfer`、`ToolManager`（可选）、`TmpFileTools`（可选，`ops.ai.tools`）、`AsyncTaskDispatcher`
  （`ops.ai.async`）、`AgentChatService`；请求元信息与文件解析分别使用 `ops.ai.data.AiMeta`、`ops.ai.util.OfficeFormatUtil`。
- **由 `AgentChatService` + 基座实现**：`/stream` 内的消息转换、系统提示注入、工具注入与过滤、工具执行、回收与回显、
  system 合并、模型 SSE 代理与 `[DONE]` 发送；`AgentChatService` 可选注入 `ToolManager`、`RagWorker`、`SkillsTools`、
  `TmpFileTools`、`HitlAgent`、`DynamicToolLoaderTools`、`RecycleTools`，并持有 `OpsSecureTransfer`、
  `ObjectMapper`、`OpenAiOpsProperties`（`ops.ai.properties`）、驱动线程池 `driverPool` 与 `AgentPromptInjector`（`HitlAgent`
  缺失时请求抛出明确异常，
  其余可选依赖缺失时对应能力不暴露）。
- **SSE 写出与事件桥接**：`SseSecureWriter` 负责信封写出；`AgentEventBridge` + `AgentToolContextAdapter` 负责事件转换与补发，
  其中 `AgentToolContextAdapter.begin` 调用 `HttpServletToolContextUtil.fillToolContext` 注入请求级上下文。
- **专用端点**：`/interject`、`/cancel`。

### O-05 `OpenAiMessageHelper`（`i2f.ai.rest.openai.model.OpenAiMessageHelper`）

- **职责**：基座 `HttpOpenAiStreamAiModel` 通过 `toOpenAiCompletionReqDto` 组装工具定义与 OpenAI 消息，请求构造与
  分片转换分别由 `convertRequest` / `convertChunk` 钩子完成；该转换仅存在于基座模型适配层内部，ops 侧请求/响应协议
  已直接使用基座 `AiMessage` 语义（`AiMessageVo` 承载 `UserMessage`/`AssistantMessage`/`SystemMessage`/`ToolMessage`）。
- **用户消息约定**：`UserMessage.text` 由 `AgentMessageConverter` 拼接 `<upload_files>` 清单；`UserMessage.files`
  存放图片附件（`AiFile.url` 为压缩后的 base64 data-url）。`toOpenAiUserMessage` 把文本与图片组装为
  `OpenAiRichUserMessage`（文本项 + `image_url` 内容项）。
- **能力限制**：非图片文件不参与 `toOpenAiUserMessage` 转换（需预处理或通过工具调用处理），适配层依赖
  `<upload_files>` 清单向模型说明附件信息。

### O-06 图片压缩与临时文件（`ImageCompressor`、`TmpFileTools`、`OpenAiOpsProperties.vision`）

- **复用**（公共能力位于 `ops.ai`）：
    - `TmpFileTools`（`i2f.springboot.ops.ai.tools`）：`saveFile`
      （上传）、文件路径解析、下载等（`/tmp-file/upload`、`/tmp-file/download`、`/tmp-file/inline`）；
    - `OpenAiOpsProperties`（`i2f.springboot.ops.ai.properties`，配置前缀 `ai.openai`，由 agent 与 openai
      共用；`ai.openai.vision.imageMaxSizeKb=256`、`imageMaxDimension=960`）；
    - `ImageCompressor.compressImage(file, "compress.jpg", maxSizeKb, maxDimension)` 与 `imageFileToBase64DataUrl`
      （由 `AgentMessageConverter` 调用）。
- **改造**：
    - 上传摘要校验使用 **SHA-256**（小写 hex）；请求字段名为 `md5`，前端同步计算 SHA-256；
    - 图片读取来源为临时文件库（`UploadTmpFileMetadata.fileUrl`），由 `TmpFileTools.getFileByUrl` 解析；
    - 压缩输出 `compress.jpg` 已存在时复用，`quality < 0` 使用原图；
    - 路径校验防止路径穿越（仅允许临时文件目录内、白名单扩展名）。

### O-07 工具类（`ops.ai.tools/**` 与基座托管工具）

表内工具类均位于公共包 `i2f.springboot.ops.ai.tools`（含 `a2a/AgentTools`、`sql/**` 等子包）；`MemoryTools` 位于
`i2f.springboot.ai.rags`，`RecycleTools` / `DynamicToolLoaderTools` 为基座 `i2f.ai.std.agent.hitl.tools` 类，均由基座或
`AiToolsAutoConfiguration` 注册为 Bean，由 `ops.agent` 与 `ops.openai` 共用。

| 工具类                                                                                                                                                                                                                                                                                                                                                                                  | 复用方式                  | 改造/注意事项                                                                                                                                                                                                                                                       |
|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `DatetimeTools`、`RandomTools`、`UidTools`、`LunarTools`、`CodecTools`、`CommandTools`、`PowershellTools`、`PythonTools`、`NodejsTools`、`GroovyTools`、`JceTools`、`DatabaseQueryTools`、`DatabaseUpdateTools`、`DatabaseMetadataTools`、`WebDownloadTools`、`LocalFileTools`、`SshTools`、`SkillManageTools`、`WebjsTools`、`OpsMcpServer*`、`sql/**`、`FileToolUtils`、`UrlSigner`、`SshToolsProperties` | 直接复用（注册进 ToolManager） | 无需改动；不依赖基座未提供的上下文键                                                                                                                                                                                                                                            |
| `TmpFileTools`                                                                                                                                                                                                                                                                                                                                                                       | 直接复用                  | 被 `/tmp-file/*` 与 `hasAttachFiles` 固定工具使用；返回 `FileAttachMessage` 由 `AgentToolResultInterceptor` 拦截                                                                                                                                                            |
| `SessionRecordTools`                                                                                                                                                                                                                                                                                                                                                                 | 复用 + 上下文桥接            | 读取 `SessionRecordTools.TOOL_CONTEXT_KEY` 与 `ToolCallContextHolder`；`AgentChatService`/`AgentToolContextAdapter` 注入 `sessionRecordsMap`，收尾 `finishEcho` 发送 `echo_session_records_map`                                                                          |
| `TruthStoreTools`                                                                                                                                                                                                                                                                                                                                                                    | 复用 + 上下文/提示桥接         | `AgentPromptInjector` 注入 Truth 提示并发送 `echo_truth_content`/`echo_truth_prompt`；收尾发送 `echo_truth_sync`（`req.truthContent`）                                                                                                                                      |
| `LoopEngineeringTools`                                                                                                                                                                                                                                                                                                                                                               | 复用 + 提示桥接             | `enableLoopEngineering` 时由 `AgentPromptInjector` 注入并发送 `echo_loop_engineering`                                                                                                                                                                                |
| `WebjsTools`                                                                                                                                                                                                                                                                                                                                                                         | 直接复用（注册）              | 前端 webjs 表单结果映射到 `session.toolPreCalledResultList`，基座跳过重复执行                                                                                                                                                                                                   |
| `AgentTools`（a2a）                                                                                                                                                                                                                                                                                                                                                                    | 复用；意图识别推荐未启用          | 见 B-05                                                                                                                                                                                                                                                        |
| `RecycleTools`（基座 `i2f.ai.std.agent.hitl.tools.RecycleTools`）                                                                                                                                                                                                                                                                                                                        | 统一使用基座类               | `ref_content` 从 `ToolCallContextHolder` 读取 `CONTEXT_KEY_RECYCLE_MAP`；`AgentToolContextAdapter.begin` 注入与 `session.recycleMap` 相同实例；`AiToolsAutoConfiguration` 注册 Bean（`i2f.springboot.ai.tools.recycle.enable`），`AgentChatService` 注入后传入包装器（仅复用 Bean，未注册时不暴露） |
| `MemoryTools`（`i2f.springboot.ai.rags.MemoryTools`）                                                                                                                                                                                                                                                                                                                                  | 复用 + 上下文桥接            | 驱动前 `MemoryTools.setMemoryBucket(memoryBucket)`，基座 `copyOf()` 传播到工具线程                                                                                                                                                                                         |
| `DynamicToolLoaderTools`（基座 `i2f.ai.std.agent.hitl.tools.DynamicToolLoaderTools`）                                                                                                                                                                                                                                                                                                    | 统一使用基座类               | 委托 `ToolManager` 动态加载工具；`AiToolsAutoConfiguration` 注册 Bean（`i2f.springboot.ai.tools.dynamic-tool-loader.enable`），`AgentChatService` 注入后传入包装器（仅复用 Bean，未注册时不暴露）                                                                                                |
| `FileAttachMessage` / `AsyncTaskMessage` 返回类型                                                                                                                                                                                                                                                                                                                                        | 适配层拦截                 | `AgentToolResultInterceptor`（基座 `HitlToolCallInterceptor`）采集到 `AgentActiveRun`，收尾回显（见 B-06/O-09）                                                                                                                                                              |

### O-08 工具管理器与技能/知识库组件

- **复用**：Spring 注入的 `ToolManager`、`SkillsTools`、`RagWorker`、`TmpFileTools`、`AgentTools`；`DynamicToolLoaderTools`、
  `RecycleTools`（`AiToolsAutoConfiguration` Bean）；embedding 缓存统一使用基座 `RagEmbeddingCache`。
- **改造**：
    - `AgentToolManagerWrapper implements ToolManager`：委托原始 `ToolManager`，`listTools()` 按请求开关过滤并合并本地
      工具（仅复用 Bean，不本地创建兜底实例），`callTool()` 调用工具；特殊返回值由基座 `HitlToolCallInterceptor`
      （`AgentToolResultInterceptor`）拦截；
    - 运行期依赖通过 `HitlRuntimeContext` 注入：`AiAgentAutoConfiguration` 注册默认 `HitlRuntimeContext`
      （`ContextHitlRuntimeContext`）与 `HitlAgent` Bean；`AiToolsAutoConfiguration` 注册 `DynamicToolLoaderTools`/
      `RecycleTools` Bean；`AgentChatService` 可选注入这些 Bean，缺失时对应本地工具不暴露；
    - 会话级以 `DelegatingHitlRuntimeContext.withEmbeddingCache` 可按需注入共享缓存，未注入时默认实现回退
      `RagEmbeddingCache.sharedEmbeddingCache()`。

### O-09 异步任务（`ops.ai.async/*`）

- **复用**：位于 `i2f.springboot.ops.ai.async` 的 `AsyncTaskDispatcher`、`AsyncTaskItem`、`AsyncTaskMessage`、
  `AsyncTaskHelper`、`AsyncTaskResolver`（由 `ops.agent` 与 `ops.openai` 共用）。
- **改造**：
    - `/async/task/query` 在 `AgentOpsController` 中遍历 `req.asyncTasks` 调用 `asyncTaskDispatcher.query`，返回结构与前端一致；
  - 工具返回 `AsyncTaskMessage` → `AgentToolResultInterceptor` 收集到 `AgentActiveRun.asyncTaskMessages`，
      `AgentToolContextAdapter.finishEcho` 发送 `echo_async_tasks`；
      - 前端异步任务状态刷新继续调用 `./async/task/query`。

### O-10 TTS（`ops.ai.tts/**`、`QwenTtsOpsController` / `ServerSpeakTtsOpsController`）

- **复用**：公共 TTS 能力位于 `ops.ai.tts`：`QwenTtsProperties`、`QwenAudioTtsWebSocket`（`i2f.springboot.ops.ai.tts.qwen`）、
  `CommandTtsSpeaker`、`TermuxTtsSpeaker`（`i2f.springboot.ops.ai.tts.cmd`）；`QwenTtsOpsController` /
  `ServerSpeakTtsOpsController` 位于 `ops.openai.controller`（OpenAI 兼容端点，随 `ops.openai` 一并移除）。
- **改造**：
    - `AgentTtsOpsController`（`@EnableConfigurationProperties(QwenTtsProperties.class)`）提供
      `/ops/agent/tts/qwen/generate`（`QwenAudioTtsWebSocket` 生成并 `saveFile`）与 `/ops/agent/tts/server/speak`
      （按 `prior` 倒序调用可用 `CommandTtsSpeaker`），协议与前端一致，前端相对路径 `./tts/...` 命中。

### O-11 属性配置（`OpenAiOpsProperties`）

- **复用**：`OpenAiOpsProperties`（位于 `i2f.springboot.ops.ai.properties`，配置前缀 `ai.openai`，含 `ai.openai.vision.*`
  等），
  由 `ops.agent` 与 `ops.openai` 共用，避免重复配置。
- **改造**：后续如需独立配置可新增 `AgentOpsProperties`（前缀 `i2f.springboot.ops.agent`），优先读取自身配置、回退
  `OpenAiOpsProperties`。

### O-12 前端资源（`resources/assets/ops/agent`）

- **复用**：以单页入口 `index.html`（内联脚本与样式，包含 Vue/ElementUI 页面逻辑、加密传输、markdown 渲染、
  多会话存储、webjs 表单、总结归档）为基础，配套 `index.css`、`role-config.json`；离线三方依赖通过 `../lib/**` 相对路径引用，
  不引入 CDN。
- **改造**：
    - 与 `resources/assets/ops/open-ai` 页面并存，随 `ops.openai` 移除一并清理；
    - 存储 key 使用 `ops:agent-chat:data`（与 openai 页面独立）；
    - 接口相对路径统一为 `../agent/...`（`stream`、`interject`、`cancel`、`tmp-file/inline` 等）；
    - 请求体增加 `sessionId`、`autoApprovalToolTags`、`summaryNeedContinue`（后端不依赖 `summaryNeedContinue`）；
    - `handleChunk` 支持 `assistant` delta、`assistant_done`、`request_tool`、`echo_tool`、`action_approval_required`、
      `action_run_status`、`action_summary_done`、`[DONE]`，多轮助手占位在定稿后新建尾部占位、结束时清理空占位；
    - 运行中插话改走 `./interject` 并乐观登记待回显，失败回退本地队列；右键中断调用 `./cancel`；
    - TTS/标签/模型/上传/下载/异步任务端点路径保持 `./...`；
    - 保留 webjs 表单弹窗、总结归档、markdown 渲染、代码编辑、多会话/本地存储等 UI 逻辑。

### O-13 ReAct 编排逻辑

- **由基座承担**：
    - 模型 SSE 代理（转发 completion 并逐行 `data:`）→ `HttpOpenAiStreamAiModel` + `HttpOpenAiModelStreamApi`；
  - 提示词与工具阶段插件装配（内置 `PromptContributor` 槽位正序拼装、`ToolContributor` + `ToolFilter` 链归约与保护名单恢复）
    → `HitlPluginCoordinator`（兼容注入入口 `HitlContextInjector`）；
  - 压缩决策（`HistoryCompressPolicy` 插件，默认 `DefaultHistoryCompressPolicy`）+ 引擎应用/回收/system 合并/归档事件
    → `HitlHistoryCompactor`（决策由 `agent.applyHistoryCompress` 应用）；
  - 模型调用编排（`ModelCallHook` / `ModelCallAround` / 载荷与进度回显）→ `HitlPluginInvoker.invokeModelWithPlugins`
    （终点 `HitlModelInvoker`）；
  - 工具执行（并行、超时、审批策略链、预执行、限额、失败熔断、`ToolCallAround` 环绕链）→ `HitlToolCallExecutor` +
    `HitlPluginInvoker`；
      - 轮次循环 → `HitlAgent.runGenerateLoop`。
- **适配层补齐**（见第二节）：系统提示注入（经 `session.promptInjector` 由 `PromptInjectorPluginAdapter` 接入
  `DYNAMIC_TURN` 槽位）、固定工具集合、特殊工具结果回传（经 `ToolCallInterceptorPluginAdapter` 接入 `ToolCallAround`
  链最内层）、sessionRecordsMap 同步、usage 回显、多轮事件协议转换。

---

## 四、与 ops.ai / ops.openai 的边界与演进方向

1. **阶段与边界**：当前 `ops/agent` 与 `ops/openai` 并行运行测试，待 `ops/agent` 稳定后将丢弃 `ops/openai`。
    - `ops.ai`（`i2f.springboot.ops.ai`）：两者的共享公共包，承载 `data`（`BaseAiOperateDto`、`AiMeta`）、`async`、
      `tools`（全部公共工具与 `a2a`/`sql` 子包）、`tts`（`cmd`/`qwen`）、`properties`（`OpenAiOpsProperties`）、
      `rag`（`RagDataSourceCollector`）、`util`（`HttpServletToolContextUtil`、`OfficeFormatUtil`、`OpenAiOptionsUtil`）；
      后续共享能力只新增到 `ops.ai`。
    - `ops.openai`：仅保留 OpenAI 兼容端点控制器（`OpenAiOpsController`、`QwenTtsOpsController`、
      `ServerSpeakTtsOpsController`）与 OpenAI 协议 DTO（`OpenAiOperateDto`、`OpenAiMessageVo`、`OpenAiCompletionDto` 等），
      不再新增共享能力；元信息统一使用 `ops.ai.data.AiMeta`；待 `ops/agent` 稳定后整包移除。
    - `ops.agent`：独立开关 `i2f.springboot.ops.agent.enable`，仅依赖 `ops.ai` 公共包，不新增对 `ops.openai` 的依赖；
      前端独立入口 `/ops/agent/` 与独立存储 key `ops:agent-chat:data`。
2. **协议自包含**：请求/响应 DTO（`AgentOperateDto`/`AiOperateDto`/`AiMessageVo` 等）、常量与事件类型
   （`AgentEventTypes`）均位于 `agent.data`，不依赖 `openai` 包的消息协议与常量接口（与基座 `HitlAgentEventType`
   同值的事件常量直接引用基座常量）；`AiOperateDto` 与 `OpenAiOperateDto` 仅共享 `ops.ai.data.BaseAiOperateDto`
   （`meta`/`enableFullAccess`/`truthContent` 与 `extractModel()`）。
3. **演进方向（可选）**：
    - `ops.openai` 移除后，`ops.ai` 中的公共包可作为长期共享层保留（若仅剩 `ops.agent` 使用，后续再评估是否更名或内聚到
      `agent` 模块）；
    - 属性配置可新增 `AgentOpsProperties`（前缀 `i2f.springboot.ops.agent`），优先读取自身配置、回退 `OpenAiOpsProperties`；
    - 若基座已按 B 系列完成原生改造，可优先采用基座能力替代适配层逻辑；
    - 调整 `ops.ai` 工具/属性引用时需回归 `SessionRecordTools`、`TruthStoreTools`、`MemoryTools` 等对
      `ToolCallContextHolder` 的隐性依赖，以及 `RecycleTools` 的上下文回收映射；
    - 前端 `localStorage` key 独立（`ops:agent-chat:data`），页面数据互不影响。

---

## 五、基座改造项回归/验证清单（未来改造时使用）

- [ ] B-01 动态模型：同一进程两会话并发不同 baseUrl/apiKey/model 不串话
- [ ] B-02 usage：流式最后一帧仅 usage 时仍能收到 `ECHO_USAGE` 且数值与模型返回一致、不重复累加
- [ ] B-03 多模态：png/jpg/jpeg/webp/bmp 压缩后 data-url 可被模型识别；非图片附件文本正确
- [ ] B-04 系统提示注入：Truth/LoopEngineering/AgentsMarkdown/SessionRecord 按条件注入且不重复、不污染历史；事件与协议一致
- [ ] B-05 意图推荐：LLM 意图识别与 embedding 推荐可切换，推荐结果进入 LRU 头部并回显事件
- [ ] B-06 工具后处理：返回 `FileAttachMessage`/`AsyncTaskMessage` 时模型可见结果文本、UI 收到对应事件与附件/任务列表
- [ ] B-07 自定义事件：新增事件类型可被上层订阅并回显
- [ ] B-08/B-09 工具过滤/固定工具：开关切换后暴露工具列表正确；固定工具不被 LRU 裁剪
- [ ] B-10 审批策略：与前端 `autoApprovalToolTags`/`enableFullAccess` 判定一致；拒绝原因回传模型与 UI
- [ ] B-11 扩展状态：sessionRecordsMap 等跨轮保留并可回传；持久化/重启恢复正确
- [ ] B-12 取消：`/cancel` 能立即终止阻塞读取并回到 `interrupted`；线程池无污染
- [ ] B-14 总结轮：手动/自动总结、needContinue、总结中工具审批、归档前后消息正确
- [ ] B-16 错误：模型异常/工具异常/流中断均有错误事件，前端可提示
- [ ] B-17 历史：关闭基座自动压缩与前端截断协同无重复裁剪
- [ ] B-18 多轮协议：事件顺序（delta → assistant → request_tool → echo_tool → tool → 下一轮 delta）稳定
- [ ] 插件机制：容器 `HitlAgentPlugin` Bean / `agent.addPlugin` / `session.addPlugin`
  注册与同名覆盖优先级符合基座 `plugin.md`；ops 场景（未注册插件）行为不变
- [ ] 旧 API 兼容：`HitlPromptInjector` / `toolCallInterceptor` / `toolCallApprovalStrategy`
  经 `HitlLegacyAdapterPlugins` 适配后行为不漂移
