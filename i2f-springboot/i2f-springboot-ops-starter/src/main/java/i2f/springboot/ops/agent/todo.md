# Agent 模块待办清单（todo）

> 关联文档：[plan.md](./plan.md)（实施计划）、[feature.md](./feature.md)（基座能力适配与 openai 包复用方式）
> 状态图例：`[ ]` 待办 ｜ `[~]` 进行中

---

## 1. 单元测试

按 [plan.md](./plan.md) 第 8 节补齐单元测试，并接入构建：

- [ ] `AgentMessageConverter` 双向转换（user/assistant/tool/system、附件、图片压缩）
- [ ] `AgentEventBridge` 事件映射（覆盖各基座事件类型与 usage 防重复）
- [ ] `AgentApprovalStrategy` 审批判定（fullAccess / auto / tags 全包含 / 空定义）
- [ ] `AgentContextMapper` 配置映射与默认值回退
- [ ] `AgentActiveRunRegistry` 注册/重复注册拒绝/注销/取消
- [ ] `AgentToolManagerWrapper` 工具过滤、固定工具收集、特殊返回值拦截
- [ ] 单元测试接入 Maven 构建

---

## 2. 集成与人工验收

- [ ] 菜单入口：Ops 首页出现 Agent 菜单，点击进入 `/ops/agent/`
- [ ] 加密开关（`encryptOutput=true`）与明文模式均可正常对话
- [ ] `/models` 加载模型列表、`/tool/tags` 加载标签
- [ ] 临时文件上传（SHA-256 摘要校验，字段名 `md5`）、下载、inline 预览（图片/Office/文本 `parsedText`）
- [ ] 普通对话：SSE 打字机（content、reasoning_content）、进度显示、usage 累计
- [ ] 工具调用：自动免审批工具自动执行并继续推理；需审批工具弹窗、批准执行、拒绝原因回传、后续推理正确
- [ ] 多轮工具循环（同一 SSE 请求内多次 tool_calls + 推理）消息展示顺序正确
- [ ] 工具结果回收（`echo_recycle_map`）、LRU 工具回显（`echo_lru_tools`）、请求载荷回显（`echo_request_payload`）
- [ ] 插话：运行中发送，安全边界投递并收到 `echo_interject`，非运行态/总结轮回退逻辑正确
- [ ] 会话总结：手动与自动触发、`needContinue` 继续对话、历史归档正确
- [ ] 异步任务工具结果展示与状态刷新（`/async/task/query`）
- [ ] webjs 表单工具（radio/checkbox）弹窗与结果回传
- [ ] TTS（千问生成、服务端播放）
- [ ] 中断/断开连接：取消后会话可继续新对话（无残留服务端状态）
- [ ] 并发多会话请求互相隔离（各自请求级模型与工具包装器）

---

## 3. 待扩展能力与基座演进

以下为基座侧可选演进项（对应 [feature.md](./feature.md) B 系列），当前由适配层补齐：

- [ ] `ECHO_USAGE` 事件（含仅含 usage 的尾分片处理）
- [ ] 多模态图片加载/压缩编码 SPI
- [ ] 系统提示注入扩展点 SPI（Truth/Memories/LoopEngineering/AgentsMarkdown/自定义）
- [ ] 工具推荐策略 SPI（embedding + LLM 意图识别）与推荐事件
- [ ] 工具结果后处理钩子（附件/异步任务/特殊结果）
- [ ] 事件类型扩展与自定义事件发射公开化
- [ ] 协作式取消/中断能力（session cancel token、关闭底层连接）
- [ ] 会话持久化存储接入与不可序列化字段处理
- [ ] 动态审批策略/标签透传
- [ ] 工具过滤（按绑定类/标签）扩展点、固定工具配置扩展点
- [ ] 总结轮：自定义提示词/语言参数、needContinue 语义、摘要类型标记
