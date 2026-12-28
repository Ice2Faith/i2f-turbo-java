# HitlAgent 通用 Agent 底座 —— 待办清单（todo）

> 关联文档：[plan.md](./plan.md)（需求与设计）、[framework.md](./framework.md)（框架设计）、[quickstart.md](./quickstart.md)
> （快速上手）、[plugin.md](./plugin.md)（插件化改造方案）
> 状态图例：`[ ]` 待办 / `[~]` 进行中 / `[x]` 已完成

---

## 1. 单元测试

按 [plan.md](./plan.md) §9 的测试计划补齐单元测试（无网络依赖，使用假 `AiModel` + 假 `ToolManager`），并接入构建：

- [x] 插件机制单元测试（`i2f-jdk/i2f-ai-std/src/test/java/i2f/ai/std/agent/plugin/` 下
  `HitlPluginMechanismTest`、`HitlPluginMessageMechanismTest`、`HitlPluginTestSupport`，共 17 组用例已落地，
  运行输出 `ALL PASS: 17 assertions groups` 与 `HitlPluginMechanismTest PASS`）
- [ ] 补齐 plan.md §9 其余场景单元测试（场景清单见 plan.md §9“待补齐”）
- [ ] 单元测试接入 Maven 构建

---

## 2. 待扩展能力

- [ ] 多模态输入与工具多模态 / 特殊返回类型扩展点
- [ ] 工具异步任务扩展点
- [ ] 前端 / 后端双通道适配（基于 `HitlAgentSessionStore` 抽象）
- [ ] 标签过滤链
- [x] `@AiService` 声明式服务代理基于 `HitlAgent` 基座重写（`complete` / 结构化返回）
    - 已实现：平级包 `i2f.ai.std.service` 下的 `HitlServices`、`proxy.HitlServiceDynamicProxyHandler`、
      `core.HitlServiceToolManager`、`core.HitlServiceEventConsumer`、`core.HitlServiceSessionMutator`、
      `exception.HitlServiceException`；旧 `AiAgent` 及其
      `AiServiceDynamicProxyHandler` / `AiServices` 已移除
    - `@AiAgents` 以 `clazz` 指定代理的 `HitlAgent` 类型（默认 `HitlAgent.class`）
    - 代理行为规则：审批默认暂停并抛异常、总结轮默认自动续跑、默认开启工具裁剪、工具/技能标签各自过滤、
      `@AiService.enable()` 保持忽略、技能/RAG 工具自动补齐
- [ ] 插件注册表按能力区分的“覆盖 / 追加”策略（当前同名统一覆盖并移至尾部，无追加配置）
- [ ] `failOpen` 降级可观测性（当前仅在 `failOpen=true` 时静默忽略，不发射事件；可考虑控制面开关或专用事件载荷）
- [ ] 压缩决策 `pauseAfter` 生效（当前为预留字段，尚未支持按策略暂停 `summary_done`）
- [ ] 压缩的 token 维度触发器（当前仅轮次维度 `maxHistoryCount`）
- [ ] 插件诊断信息（命中 / 跳过 / 耗时）汇总事件或日志字段
- [ ] 插件级配置对象（替代 `HitlAgentContext` 持续膨胀的布尔开关）
