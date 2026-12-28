# Agent 模块待办清单（todo）

> 关联文档：[plan.md](./plan.md)（实施计划）、[feature.md](./feature.md)（基座能力适配与 ops.ai 公共包复用方式）
> 状态图例：`[ ]` 待办 ｜ `[~]` 进行中 ｜ `[x]` 已完成 ｜ `[-]` 本次不处理（已确认）

---

## 0. 已知问题与不处理项

### A-1 [High] 存量 localStorage 数据为 OpenAI 协议结构，未做兼容转换

- [-] **不处理**：不提供存量 localStorage 历史兼容；后续如需支持，可按下方方案转换。
- **位置**：
  `src/main/resources/assets/ops/agent/js/store-data-mixins.js`（`loadData()`，L4-L24）、
  `src/main/resources/assets/ops/agent/index.html`（`getDataKey()` L2386-L2387、`extraMessageContent` L3079-L3093、usage 模板
  L452-L459、编辑保存 L2450、导入校验 L2477）
- **问题**：持久化 key 为 `ops:agent-chat:data`，`loadData()` 直接赋值 `$data`，无 `dataVersion` 校验与转换逻辑。
  页面按 `item[item.type].text`、`thinking`、`toolCallRequestList`、`usage.inputTokens` 读取；浏览器中若存有 OpenAI
  协议结构的数据：
  `{role, content, reasoning_content, tool_calls, tool_call_id, prompt_tokens/completion_tokens/total_tokens}`，
  会出现以下问题。
- **故障场景**：
    1. 加载此类数据后 `item[item.type].text` 为 `undefined`，消息区统一显示 `[未收到任何内容]`，thinking/工具卡片丢失；
    2. 复制/编辑/重做/TTS 读取 `.text` 得到 `undefined`，剪贴板/弹窗显示 `undefined`；
    3. 在此类数据上继续发送：后端 `AgentMessageConverter` 按 `UserMessage.getText()`/`AssistantMessage.getText()`
       取到 `null`，
       模型丢失历史上下文；`role:"tool"` 消息反序列化为 `AiMessageVo{type:"tool", tool:null}`，
       转成 `ToolMessage` 时 `id`/`request` 为 `null`，基座丢弃或向兼容网关发送非法 tool 消息导致上游 400；
    4. usage 字段名不匹配，token 统计空白/NaN，`incrUsage` 判 `!usage.inputTokens` 直接跳过；
    5. 导入 OpenAI 协议结构的 JSON 会话文件时 `item[item.type].text` 校验失败，整个导入被拒。
- **备用方案**：
    - 方案一（推荐，保留用户历史）：在 `loadData()` 中先做幂等转换后再赋值，并在 `metas` 记录 `dataVersion=2`：
        - `role -> type`（user/system/assistant/tool），`content -> text`，`reasoning_content -> thinking`；
        - `tool_calls[i].function.{name,arguments} -> toolCallRequestList[{id,name,arguments}]`；
        - `tool_call_id -> tool.id`，tool 的 `content -> text`；
        - `usage.prompt_tokens/completion_tokens/total_tokens -> inputTokens/outputTokens/totalTokens`；
        - 二次加载检测到 `dataVersion=2` 直接跳过。
    - 方案二（最小改动）：`getDataKey()` 改为 `ops:agent-chat:data:v2`（需提示用户历史不可见）。

### A-6 [Low] 基座 Bean 装配依赖（不处理）

- [-] **不处理**：保留仅复用基座 Bean 的现状（`HitlAgent` Bean 缺失时抛明确异常）。
- **位置**：
  `src/main/java/i2f/springboot/ops/agent/service/AgentChatService.java`（`createAgent()`、`collectLocalToolBeans()`）、
  `src/main/java/i2f/springboot/ops/agent/support/AgentToolManagerWrapper.java`
- **现状**：`AgentToolManagerWrapper` 不本地创建 `DynamicToolLoaderTools`/`RecycleTools`；
  `createAgent()` 在无 `HitlAgent` Bean 时直接抛 `IllegalStateException`。
  基座 `i2f.springboot.ai.agent.hitl.enable`、`i2f.springboot.ai.tools.dynamic-tool-loader.enable`、
  `...tools.recycle.enable` 默认均为 `true`，正常部署无影响；若某环境显式关闭其中任一项：
    - `dynamic_tool`/`recycle` 工具会从工具列表消失；
    - 或 `/stream` 在请求时才抛 500。
- **可选改进**：启动时（如 `AgentChatService` 的 `@PostConstruct` 或 `AgentOpsAutoConfiguration`）做一次装配自检，
  缺 Bean/关闭开关时快速失败并输出明确提示；或在配置/文档中注明这三个开关为 ops agent 必需。

---

## 1. 单元测试

按 [plan.md](./plan.md) 第 8 节补齐单元测试，并接入构建：

- [ ] `AgentMessageConverter` 转换（user/assistant/tool/system、附件、图片压缩、回显载荷）
- [ ] `AgentEventBridge` 事件映射（覆盖各基座事件类型与 usage 防重复）
- [ ] `AgentApprovalStrategy` 审批判定（fullAccess / auto / tags 全包含 / 空定义）
- [ ] `AgentContextMapper` 配置映射与默认值回退
- [ ] `AgentActiveRunRegistry` 注册/重复注册拒绝/注销/取消
- [ ] `AgentToolManagerWrapper` 工具过滤、固定工具收集、委托调用
- [ ] `AgentToolResultInterceptor` 特殊返回值拦截（附件/异步任务）
- [ ] 单元测试接入 Maven 构建

---

## 2. 集成与人工验收

- [ ] 菜单入口：Ops 首页出现 Agent 菜单，点击进入 `/ops/agent/`
- [ ] 加密开关（`encryptOutput=true`）与明文模式均可正常对话
- [ ] `/models` 加载模型列表、`/tool/tags` 加载标签
- [ ] 临时文件上传（SHA-256 摘要校验，字段名 `md5`）、下载、inline 预览（图片/Office/文本 `parsedText`）
- [ ] 普通对话：SSE 打字机（`AssistantMessageChunk.text`、`AssistantMessageChunk.thinking`）、进度显示、usage 累计（`AiUsage`）
- [ ] 工具调用：自动免审批工具自动执行并继续推理；需审批工具弹窗、批准执行、拒绝原因回传、后续推理正确
- [ ] 多轮工具循环（同一 SSE 请求内多次 `toolCallRequestList` 工具调用 + 推理）消息展示顺序正确
- [ ] 工具结果回收（`echo_recycle_map`）、LRU 工具回显（`echo_lru_tools`）、请求载荷回显（`echo_request_payload`）
- [ ] 插话：运行中发送，安全边界投递并收到 `echo_interject`，非运行态/总结轮回退逻辑正确
- [ ] 会话总结：手动与自动触发、`needContinue` 继续对话、历史归档正确
- [ ] 收尾事件：`echo_truth_sync`、`echo_attach_files`、`echo_async_tasks`、`echo_session_records_map` 按序回显
- [ ] 异步任务工具结果展示与状态刷新（`/async/task/query`）
- [ ] webjs 表单工具（radio/checkbox）弹窗与结果回传
- [ ] TTS（千问生成、服务端播放）
- [ ] 中断/断开连接：取消后会话可继续新对话（无残留服务端状态）
- [ ] 并发多会话请求互相隔离（各自请求级模型与工具包装器）

---

## 3. 待扩展能力与基座演进

以下为基座侧可选演进项（对应 [feature.md](./feature.md) B 系列），当前由适配层补齐；基座已落地插件机制
（`HitlAgentPlugin`，详见基座 `agent/docs/plugin.md`），部分扩展点已有插件形态，ops 适配层仍通过旧 API 接入并由基座
`HitlLegacyAdapterPlugins` 适配，行为不变：

- [ ] `ECHO_USAGE` 事件（含仅含 usage 的尾分片处理）
- [ ] 多模态图片加载/压缩编码 SPI
- [ ] 系统提示注入增强：基座已提供 `PromptContributor` 槽位与事件类型，ops 细分事件承载的条件/去重 SPI 仍待扩展
- [ ] 工具推荐策略：基座已有 `ToolFilter` 插件扩展点，内置仅 `LruToolFilter`（embedding 推荐）；LLM 意图识别与推荐事件待扩展
- [ ] 工具结果后处理：基座已有 `ToolCallAround` 与控制面拦截器适配（ops 经 `AgentToolResultInterceptor` 实现）；内置附件/异步任务识别待扩展
- [ ] 事件类型扩展与自定义事件发射公开化
- [ ] 协作式取消/中断能力（session cancel token、关闭底层连接）
- [ ] 
  会话持久化存储接入与不可序列化字段处理（插件接线字段 `promptInjector`/`plugins`/`pluginPipeline`/`pluginPipelineDirty`
  为 transient）
- [ ] 动态审批策略/标签透传：基座已有 `ApprovalPolicy` 插件链，旧策略经 `ApprovalStrategyPluginAdapter` 接入；前端标签透传与
  definition 摘要待扩展
- [ ] 工具过滤/固定工具：基座已有 `ToolFilter` 插件扩展点与 `protectedToolNames` 保护名单，内置仅 LRU 与四类固定工具
- [ ] 总结轮：自定义提示词/语言参数、needContinue 语义、摘要类型标记
- [ ] ops 适配层迁移至插件化新 API（以 `PromptContributor`/`ToolFilter`/`ApprovalPolicy` 替代旧 API 适配器，行为保持一致）
