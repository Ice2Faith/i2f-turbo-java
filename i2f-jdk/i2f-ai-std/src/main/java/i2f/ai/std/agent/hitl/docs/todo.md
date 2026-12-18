# HitlAgent 通用 Agent 底座 —— 待办清单（todo）

> 关联文档：[plan.md](./plan.md)（需求与设计）、[framework.md](./framework.md)（框架设计）、[quickstart.md](./quickstart.md)
> （快速上手）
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
- [ ] 标签过滤链、工具拦截器、中断开关
- [ ] `AiServiceDynamicProxyHandler` 基于 `HitlAgent` 基座重写（`complete` / `extraToolList` / 结构化返回）
