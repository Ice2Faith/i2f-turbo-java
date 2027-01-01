# HitlAgent 框架文档

HitlAgent 是一个 **HITL(Human-In-The-Loop)可中断 Agent 基座**:以 ReAct 循环为核心,
内置插件系统、工具审批、会话压缩、可观测事件等机制,做到**模型无关、存储无关、前端无关**,
可嵌入任何 Java 应用。

本套文档以**基座(`i2f-ai-std`)**与**模型扩展(`i2f-ai-rest-openai`)**为基础;
三个 SpringBoot 装配模块(`i2f-springboot-ai-starter`、`i2f-springboot-ai-mcp-server`、
`i2f-springboot-ai-mcp-client`)同属核心设计的一部分。
应用案例与测试工程仅作参考,不在此展开。

## 文档索引

| 文档                                                                                 | 内容                                                   |
|------------------------------------------------------------------------------------|------------------------------------------------------|
| [references/01-architecture.md](references/01-architecture.md)                     | 框架设计思想:三层模型、单飞驱动、ReAct 循环、运行状态机                      |
| [references/02-framework.md](references/02-framework.md)                           | 框架结构:核心类、包结构、对外 API、驱动模型、会话持久化                       |
| [references/03-quickstart.md](references/03-quickstart.md)                         | 快速上手:最小装配、第一个会话、插话、审批、配置速查、FAQ                       |
| [references/04-plugins.md](references/04-plugins.md)                               | 插件系统:12 类扩展点、管线合并优先级、内置插件                            |
| [references/05-prompt.md](references/05-prompt.md)                                 | 提示词槽位与动态注入(STABLE/DYNAMIC)                           |
| [references/06-approval.md](references/06-approval.md)                             | 工具审批系统(HITL 核心)                                      |
| [references/07-compression.md](references/07-compression.md)                       | 会话压缩与总结、历史归档、回收                                      |
| [references/08-tools.md](references/08-tools.md)                                   | 工具体系:统一契约、@Tool 注解/编程式写工具、Groovy 动态工具、执行上下文、LRU、委托调用 |
| [references/09-mcp.md](references/09-mcp.md)                                       | MCP 网关与服务端暴露、三协议族、上下文透传、认证与变更、mcp.json 接入            |
| [references/10-services.md](references/10-services.md)                             | 声明式 @AiService 服务代理                                  |
| [references/11-observability.md](references/11-observability.md)                   | 事件可观测性                                               |
| [references/12-model-extension.md](references/12-model-extension.md)               | 模型契约与扩展(openai/anthropic/ollama)                     |
| [references/13-springboot-integration.md](references/13-springboot-integration.md) | 三个 SpringBoot starter 的装配与配置                         |
| [references/14-client-development.md](references/14-client-development.md)         | WEB(SSE 事件流)与 Native(桌面/移动 GUI)客户端开发                 |

## 最小上手

### 方式一:SpringBoot(推荐)

引入 `i2f-springboot-ai-starter`(
自动装配模型、Agent、工具,详见 [references/13-springboot-integration.md](references/13-springboot-integration.md)),
配置模型:

```yaml
i2f:
  springboot:
    ai:
      model:
        rest-openai:
          base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
          api-key: ${AI_API_KEY}   # 密钥走环境变量,禁止明文
          model: qwen-plus
```

注入即用:

```java

@Autowired
private HitlAgent agent;

public void chat() {
    HitlAgentSession session = agent.createSession(new HitlRequest(), new HitlAgentContext());
    session.onEvent(event -> System.out.println(event.getType() + " => " + event.getData()));
    agent.append(session, new HitlRequest().user("你好,介绍一下你自己"));
}
```

### 方式二:纯 Java

```java
// 1. 模型:OpenAI 兼容 HTTP 实现(i2f-ai-rest-openai)
HttpOpenAiAiModel model = new HttpOpenAiAiModel();
model.

setBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1");
model.

setApiKey(System.getenv("AI_API_KEY"));
        model.

setModel("qwen-plus");

// 2. 运行期依赖:默认实现,注入模型与工具管理器
DefaultHitlRuntimeContext runtime = new DefaultHitlRuntimeContext();
runtime.

setModel(model);
runtime.

setToolManager(toolManager); // 任意 ToolManager 实现(本地或 MCP 网关)

// 3. 引擎
HitlAgent agent = new HitlAgent();
agent.

setRuntimeContext(runtime);

// 4. 建会话、订阅事件
HitlAgentSession session = agent.createSession(new HitlRequest(), new HitlAgentContext());
session.

onEvent(event ->System.out.

println(event.getType() +" => "+event.

getData()));

// 5. 追加消息:空闲态下当前线程同步驱动,直到暂停点或结束
        agent.

append(session, new HitlRequest().

user("你好"));
```

## 关键概念速览

- **三层模型**:`HitlAgentContext`(控制面)/ `HitlAgentSession`(数据面)/ `HitlAgent`(引擎),外加 `HitlRuntimeContext`(
  运行期依赖)。
- **单飞驱动**:同一时刻只有一个线程驱动会话;其余消息只入 FIFO 待投递队列,在安全边界插话。
- **运行状态机**:`running / finish / interrupted / error / approval / limited / summary_done`。
- **插件即能力**:12 类扩展点统一为 `HitlAgentPlugin`,按 order 排序、failOpen 容错、同名覆盖。
- **工具统一契约**:Agent 只依赖 `ToolManager`(listTools/support/callTool),本地工具与 MCP 远程工具无差别调用。
- **HITL 审批**:危险工具调用经 `ApprovalPolicy` 拦截,暂停等待人工 `resolveApproval`。
