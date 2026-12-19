# HitlAgent 通用 Agent 底座 —— 待办清单（todo）

> 关联文档：[plan.md](./plan.md)（需求与设计）、[framework.md](./framework.md)（框架设计）、[quickstart.md](./quickstart.md)
> （快速上手）、[plugin.md](./plugin.md)（声明式服务插件）
> 状态图例：`[ ]` 待办 / `[~]` 进行中

---

## 1. 单元测试

按 [plan.md](./plan.md) §9 的测试计划补齐单元测试（无网络依赖，使用假 `AiModel` + 假 `ToolManager`），并接入构建：

- [ ] 补齐 plan.md §9 单元测试
- [ ] 单元测试接入 Maven 构建

---

## 2. 待扩展能力

- [ ] 多模态输入与工具多模态 / 特殊返回类型扩展点
- [ ] 工具异步任务扩展点
- [ ] 前端 / 后端双通道适配（基于 `HitlAgentSessionStore` 抽象）
- [ ] 标签过滤链
- [~] `AiServiceDynamicProxyHandler` 基于 `HitlAgent` 基座重写（`complete` / 结构化返回）
    - 已实现：`hitl/service` 下的 `HitlServices`、`HitlServiceDynamicProxyHandler`、`HitlServiceToolManager`、
      `HitlServiceEventConsumer`、`HitlServiceException`、`HitlServiceSessionMutator`
    - `@AiAgents` 以 `hitlClass` 指定代理的 `HitlAgent` 类型（处理器仅解析 `hitlClass`，`clazz` 已标记 `@Deprecated`
      且不参与解析）
    - 代理行为规则：审批默认暂停并抛异常、总结轮默认自动续跑、默认开启工具裁剪、工具/技能标签各自过滤、
      `@AiService.enable()` 保持忽略、技能/RAG 工具自动补齐
