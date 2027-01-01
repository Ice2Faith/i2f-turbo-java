# 09 MCP 网关与协议

## 双向定位

MCP 在框架里是**双向**的:

| 方向  | 角色                  | 关键类型                                                          | 目的                                         |
|-----|---------------------|---------------------------------------------------------------|--------------------------------------------|
| 消费侧 | 把外部 MCP 工具给 Agent 用 | `McpToolProvider` + `AbstractMcpToolGatewayManager`           | 远程工具伪装成本地 `ToolManager`([08](08-tools.md)) |
| 生产侧 | 把本地工具暴露为 MCP 服务     | `McpServerProvider` / `McpServerExposer` / `@McpServerExpose` | 本进程工具供外部 Agent 调用                          |

```mermaid
flowchart TD
    AGENT["HitlAgent<br/>(runtime.toolManager)"]
    GW["AbstractMcpToolGatewayManager<br/>(provider. 前缀路由)"]
    P["McpToolProvider<br/>(远端 MCP 服务)"]
    LT["本地工具<br/>(@Tool 注解 / Groovy 等)"]
    SRV["McpServerExposer / @McpServerExpose"]
    EXT["外部 Agent"]

    AGENT --> GW
    GW -->|"前缀路由转发"| P
    LT -->|"本地注册"| AGENT
    LT -->|"暴露"| SRV
    SRV -->|"MCP 端点供调用"| EXT
```

## 消费侧:MCP 网关 ToolManager

- `McpToolProvider extends ToolManagerContract`,附加 `getName()`(命名空间)与 `getDescription()`;
- `AbstractMcpToolGatewayManager implements ToolManager` 聚合多个 provider:
    - `listTools`:各 provider 工具名统一加 `provider.` 前缀(`wrapPrefixName`);
    - `support / callTool`:按前缀路由(`unwrapPrefixName`)转发到对应 provider;
    - 单个 provider 异常**不拖垮整个网关**(忽略并继续);
- `ContextMcpToolGatewayManager`:从命名上下文/容器收集所有 `McpToolProvider`。

由于网关本身就是一个 `ToolManager`,把 Agent 的 `runtime.toolManager` 换成网关,
Agent 即**零改动**获得远程工具调用能力——这正是 ToolManager 统一契约的落点([08](08-tools.md))。

## 生产侧:工具暴露

暴露策略三级(由宽到严):

1. **规则**:`rules` 列表,按 `pattern`(名称通配)、`include-tags` / `exclude-tags`(标签)决定暴露与否;
2. **注解**:`@McpServerExpose` 标注工具;
3. **默认**:`default-expose` 兜底(默认全部暴露)。

## 协议族(由 i2f-ai-rest-openai 提供实现)

| 协议           | 说明                                                                        |
|--------------|---------------------------------------------------------------------------|
| 官方 MCP v2024 | 有状态:initialize 握手 + tools/list + tools/call,JSON-RPC 2.0                  |
| 官方 MCP v2026 | 无状态(2026-07-28):无 initialize 握手,server/discover + tools/list + tools/call |
| Simple MCP   | 私有轻量协议,HMAC 签名认证(app-id/app-key)                                          |

对应 DTO 与客户端/服务端实现均在 `i2f.ai.rest.mcp.*` 包族中。

## 上下文透传(Simple MCP)

Simple MCP 协议在工具调用时携带 `context` 字段,把调用方 `ToolCallContextHolder` 上下文跨进程透传,
远端工具**像本地一样**通过 `ToolCallContextHolder.get(...)` 访问会话/请求上下文([08](08-tools.md)):

- 客户端 `HttpSimpleMcpClientToolProvider.callTool`:
  `ToolCallContextHolder.copyOf()` 快照 → 序列化 → 写入 `McpCallPayloadDto.context` 随请求上送(并参与 HMAC 签名);
- 服务端(`SpringHttpSimpleMcpController` / `HttpSimpleMcpInBoundHandler`):
  反序列化 context → `ToolCallContextHolder.replaceAs(contextMap)` 恢复 → 调用工具 → `finally clear()`;
- 限制:v2024/v2026 协议无此字段,该透传为 **Simple MCP 专属**;上下文值需可序列化。

```mermaid
sequenceDiagram
    participant A as "调用方 Agent 进程"
    participant C as "HttpSimpleMcpClientToolProvider"
    participant S as "Simple MCP 服务端"
    participant T as "远端工具"

    A->>C: "callTool(req)"
    C->>C: "ToolCallContextHolder.copyOf() 快照"
    C->>S: "请求 + context(序列化,参与 HMAC 签名)"
    S->>S: "验签(app-id / timestamp / nonce)"
    S->>T: "replaceAs() 恢复上下文后调用"
    T-->>S: 结果
    S-->>C: 响应
    C-->>A: 结果
```

**最大化序列化(jumpError)踩坑提醒**:客户端上下文序列化器(`createPayloadContextSerializer`)
配置 `jumpError=true` + `nullExclude=true` 的**最大化透传**策略:null 值剔除、序列化异常的字段
**静默跳过而非报错**。因此不可序列化的值(如 lambda、动态代理、含不可序列化成员的运行时对象)
会被悄悄丢弃、无任何日志提示,远端工具 `get(key)` 静默返回 null,难以排查。
需要跨进程使用的 holder 键应放入可序列化类型(基本类型/字符串/Map/POJO 等);仅本地使用的键不受此限。

**设计价值:为 MCP server 提供额外执行上下文**。透传的 context 使服务端获得调用方的完整执行上下文,典型用途:

- **权限验证**:客户端把用户身份、租户、认证令牌等预置入 holder,
  服务端工具内(或自定义 `HttpSimpleMcpServer` Bean 的调用前拦截中)经 `ToolCallContextHolder.get(key)` 取出做鉴权,
  无需为每个工具增加身份参数;
- **附加业务信息传递**:租户 ID、traceId、用户偏好、会话标识等业务信息随工具调用自动携带到远端,
  远端工具与本地工具写法一致;
- **横向切面处理**:通过自定义 `HttpSimpleMcpServer` Bean 在 `callTool` 前统一读取 context,
  实现统一鉴权、审计埋点等切面逻辑。

## SpringBoot 服务端(i2f-springboot-ai-mcp-server)

| 组件                      | 说明                                                                                              |
|-------------------------|-------------------------------------------------------------------------------------------------|
| `provider`              | 暴露规则装配(`default-expose` + `rules`)                                                              |
| `official.v2024.stream` | Streamable HTTP + JSON-RPC 2.0,`server-name/server-version`,springweb 传输(默认开启),bearer-token 白名单 |
| `official.v2026.stream` | 无状态版,额外支持 `server/discover` 说明文本与 tools/list 缓存(TTL + CacheableResult 语义)                       |
| `simple`                | HMAC 认证(app-list),springweb 默认开启 / netty 独立端口可选                                                 |
| 认证                      | `StreamMcpServerAuthFilter` / `StaticStreamMcpServerAuthFilter`                                 |

## 认证与变更

| 协议               | 默认认证                                                                                     | 自定义替换入口                                                                            |
|------------------|------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------|
| Simple MCP       | HMAC 签名:app-id + timestamp 窗口(`expire-window-minutes`)+ nonce 防重放 + content/context 参与签名 | `HttpSimpleServerAppDetailProvider` Bean(app 来源)或 `HttpSimpleMcpServer` Bean(整体接管) |
| 官方 v2024 / v2026 | Bearer token 白名单(`StaticStreamMcpServerAuthFilter`,`enable` + `allow-tokens`)            | `StreamMcpServerAuthFilter` Bean                                                   |

变更方法(均为 `@ConditionalOnMissingBean` 语义,自定义 Bean 即替换内置实现):

1. **Simple MCP,只换 app 来源**(最常见,如 appKey 存数据库):
   提供 `HttpSimpleServerAppDetailProvider` Bean,按 appId 返回 `HttpSimpleMcpAppItem`;
2. **Simple MCP,换认证逻辑**:提供 `HttpSimpleMcpServer` Bean 完全接管(内置实现被跳过);
   内置验签参数可配置 `expire-window-minutes` / `hmac-name`;
   nonce 防重放依赖容器中的 `IExpireCache` Bean(缺省时跳过 nonce 检查);
3. **官方协议,换认证过滤器**:实现
   `StreamMcpServerAuthFilter.verify(ServerJsonRpcRequest payload, HttpHeaders headers)`,
   声明为 Bean 即可替换内置静态白名单(可接入数据库 token、OAuth、IP 白名单等);
4. **客户端侧**:Simple MCP 客户端实例配置 `app-id / app-key / hmac-name`;
   官方协议客户端实例配置 `bearer-token`(见 sample yml)。

## SpringBoot 客户端(i2f-springboot-ai-mcp-client)

| 组件               | 说明                                                                                                                          |
|------------------|-----------------------------------------------------------------------------------------------------------------------------|
| `simple`         | HMAC 客户端实例列表                                                                                                                |
| `official.v2024` | `stream` 实例列表 + `stdio`(StdioJsonRpcMcpClientToolProvider)+ `solon`(官方 SDK,支持 STDIO/SSE/STREAMABLE/STREAMABLE_STATELESS 通道) |
| `official.v2026` | `stream` 实例列表(无状态)                                                                                                          |
| `creator`        | 声明式创建,**兼容 Claude Desktop mcp.json**,支持 `http / simple / stdio` 三种类型,也可读 `./mcp/mcp.json` 或 classpath 资源                    |

客户端装配产出的 `McpToolProvider` Bean 被网关(`ContextMcpToolGatewayManager`)收集,
Agent 即可调用外部工具。

## 服务接入(mcp.json)

服务端编写完成后,其他使用方以 **mcp.json** 声明接入;各协议端点:

| 协议              | 端点                                                   |
|-----------------|------------------------------------------------------|
| 官方 v2024 stream | `POST /v2024/mcp`(JSON-RPC 2.0)                      |
| 官方 v2026 stream | `POST /v2026/mcp`                                    |
| Simple MCP      | `GET /mcp/tool/list` + `POST /mcp/tool/call`(HMAC 头) |

Claude Desktop 风格 mcp.json(接入官方协议):

```json
{
  "mcpServers": {
    "i2f-ai-tools": {
      "type": "http",
      "url": "http://localhost:9999/v2024/mcp",
      "headers": {
        "Authorization": "Bearer your-token"
      }
    }
  }
}
```

同生态接入:本框架客户端(`i2f-springboot-ai-mcp-client`)的 `creator` **兼容 Claude Desktop mcp.json**,
支持 `http / simple / stdio` 三种类型,也可读 `./mcp/mcp.json` 或 classpath 资源:

```json
{
  "mcpServers": {
    "demo-http": {
      "type": "http",
      "url": "http://localhost:9999/v2024/mcp",
      "headers": { "Authorization": "Bearer xxx" },
      "timeout": 60000
    },
    "demo-simple": {
      "type": "simple",
      "url": "http://localhost:8811/",
      "app-id": "xxx",
      "app-key": "xxx",
      "hmac-name": "HmacSHA256"
    },
    "demo-stdio": {
      "type": "stdio",
      "command": "java",
      "args": ["-jar", "./agent/i2f-tools-agent.jar"],
      "env": { "APP_HOME": "./agent" },
      "cwd": "./"
    }
  }
}
```

- `type=http`:官方 Streamable HTTP 端点,`headers` 携带 `Authorization: Bearer <token>`(对应服务端 `bearer-token`
  白名单);
- `type=simple`:私有 Simple MCP,`app-id / app-key / hmac-name` 与服务端 `app-list` 对应;
- `type=stdio`:子进程标准输入输出(JSON-RPC),适用于本地启动 Agent 进程。

## 配置样例

完整配置见各模块 `src/main/resources/sample/`:

- `i2f-springboot-ai-mcp-server`:application-ai-mcp-server.yml、mcp-server.json;
- `i2f-springboot-ai-mcp-client`:application-ai-mcp-client.yml。

详见 [13-springboot-integration](13-springboot-integration.md)。
