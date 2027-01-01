---
name: hitl_agent_docs
description: HitlAgent 框架(HITL 可中断 Agent 基座)文档技能。用于了解/开发/扩展/定制 i2f-ai-std 的 HitlAgent 基座、i2f-ai-rest-openai 模型扩展与三个 SpringBoot AI starter(ai-starter/ai-mcp-server/ai-mcp-client):架构设计、插件系统、工具审批、会话压缩、可观测事件、MCP 网关、动态工具、提示词注入、声明式服务与 SpringBoot 集成。
version: 1.0
author: Ice2Faith
---

# HitlAgent 框架文档技能

- 本技能是 HitlAgent 框架文档套件的**索引入口**:正文只做导读,细节在各主题文档中
- 阅读方式:**先按需定位主题 → 打开对应文档**,不必一次读完所有文档
- 文档相对路径均基于本目录(`./`),主题文档位于 `references/` 子目录

## 适用场景

- 了解框架架构:三层模型、单飞驱动、运行状态机、ReAct 循环
- 扩展行为:编写插件(提示词/消息/历史/模型/工具/审批 12 类扩展点)
- 实现需求:工具审批(HITL)、会话压缩、动态工具、注解工具编写、执行上下文、委托调用、提示词注入
- 集成联调:接入新模型、MCP 工具(消费侧/生产侧)、MCP 认证定制、mcp.json 声明接入、声明式 @AiService、SpringBoot 装配
- 客户端开发:WEB Agent(SSE 事件流)、桌面/移动 Native GUI Agent(事件驱动 UI)

## 文档索引

| 文档                                                                                 | 主题                                                                 | 何时读                  |
|------------------------------------------------------------------------------------|--------------------------------------------------------------------|----------------------|
| [readme.md](readme.md)                                                             | 总览、文档索引、两条最小上手路径(SpringBoot / 纯 Java)                              | 入门、接入依赖、写第一段对话       |
| [references/01-architecture.md](references/01-architecture.md)                     | 三层模型、单飞驱动、运行状态机、ReAct 循环、一致性保障                                     | 理解框架如何运转             |
| [references/02-framework.md](references/02-framework.md)                           | 框架结构:核心类、包结构、对外 API、驱动模型、会话持久化                                     | 梳理源码结构/寻找入口          |
| [references/03-quickstart.md](references/03-quickstart.md)                         | 快速上手:最小装配、第一个会话、插话、审批、配置速查、FAQ                                     | 写第一段对话、调试            |
| [references/04-plugins.md](references/04-plugins.md)                               | 12 类扩展点矩阵、管线合并优先级、内置插件                                             | 需要扩展/替换任何内置行为        |
| [references/05-prompt.md](references/05-prompt.md)                                 | 提示词槽位(STABLE/DYNAMIC)、KV Cache 优化、委托调用尾消息                          | 注入/调整系统提示词           |
| [references/06-approval.md](references/06-approval.md)                             | 工具审批门、标签放行默认策略、resolveApproval、AiTags 标签表                          | 做工具审批/安全控制           |
| [references/07-compression.md](references/07-compression.md)                       | 会话压缩(总结/截断)、历史归档、回收、孤儿裁剪                                           | 长会话 token 控制         |
| [references/08-tools.md](references/08-tools.md)                                   | 工具统一契约、@Tool 注解/编程式写工具、Bean 自动发现、Groovy 动态工具、执行上下文 holder、LRU、委托调用 | 编写/接入工具或调整工具行为       |
| [references/09-mcp.md](references/09-mcp.md)                                       | MCP 网关(消费侧)、服务端暴露(生产侧)、三协议族、上下文透传、认证与变更、mcp.json 接入                | 接外部 MCP 或对外暴露 MCP 服务 |
| [references/10-services.md](references/10-services.md)                             | 声明式 @AiService 动态代理、异常语义、请求级工具隔离                                   | 以接口方式编写 AI 服务        |
| [references/11-observability.md](references/11-observability.md)                   | 事件全表(echo_/action_)、典型场景组合                                         | 前端渲染、审计、调试           |
| [references/12-model-extension.md](references/12-model-extension.md)               | AiModel/StreamAiModel 契约、openai/anthropic/ollama 家族模式              | 接入新模型                |
| [references/13-springboot-integration.md](references/13-springboot-integration.md) | 三个 starter 装配清单与配置键(i2f.springboot.ai.*)                           | SpringBoot 集成、调配置    |
| [references/14-client-development.md](references/14-client-development.md)         | WEB(SSE 事件流)与 Native(桌面/移动 GUI)客户端开发通用路径                           | 开发自己的 Agent 客户端      |

## 关键事实速览

- **三层模型**:`HitlAgentContext`(控制面)/ `HitlAgentSession`(数据面)/ `HitlAgent`(引擎)+ `HitlRuntimeContext`(
  运行期依赖)
- **运行状态机**:`running / finish / interrupted / error / approval / limited / summary_done`
- **公开入口
  **:`createSession` / `append` / `appendMessage` / `resume` / `resolveApproval` / `complete` / `completeAutoContinue`
- **单飞驱动**:同一时刻仅一个线程驱动会话;其余消息入 FIFO 待投递队列,在安全边界(最后一条不能是带 tool_calls 的
  assistant)插话
- **插件即能力**:12 类扩展点统一为 `HitlAgentPlugin`,管线合并优先级(低→高):内置 → 旧 API 适配器 → 容器 → Agent →
  Session,同名后者覆盖
- **工具统一契约**:Agent 只依赖 `ToolManager`(listTools/support/callTool);本地工具经 `@Tool/@ToolParam/@Tools` 注解编写(
  Spring Bean 自动发现,或 `./tools/*.groovy` 动态热载),远程工具经 MCP 网关 `provider.`
  前缀路由,无差别调用;`ToolCallContextHolder` 提供执行线程上下文
- **MCP 认证与接入**:Simple MCP 用 HMAC 签名(app-id/app-key),官方协议用 bearer-token
  白名单;自定义 `HttpSimpleServerAppDetailProvider` / `HttpSimpleMcpServer` / `StreamMcpServerAuthFilter` Bean
  即可变更认证;接入方以 mcp.json 声明(http/simple/stdio),官方端点 `/v2024/mcp`、`/v2026/mcp`,Simple MCP
  端点 `/mcp/tool/list` + `/mcp/tool/call`
- **审批默认策略**:`AnyTagAllowHitlToolCallApprovalStrategy([auto])`,命中允许标签放行,否则需人工审批(fail-closed)
- **压缩默认阈值**:`maxHistoryCount=30` 触发;限额:`maxInferCount=300`、`maxToolCallCount=300`

## 注意事项

- 文档范围:基座(`i2f-ai-std`)+ 模型扩展(`i2f-ai-rest-openai`)+ 三个 SpringBoot
  装配模块(`i2f-springboot-ai-starter` / `ai-mcp-server` / `ai-mcp-client`);应用案例与测试工程仅作参考,不在此展开
- 描述与实现以源码为准:文档依据当前源码撰写,若发现不一致,应以源码行为为准
- 涉及修改源码前,请先阅读对应主题文档并确认扩展点与契约,避免破坏基座兼容性
