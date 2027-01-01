# 13 SpringBoot 集成(三个 starter)

## 模块定位

| 模块                             | 定位                                                    |
|--------------------------------|-------------------------------------------------------|
| `i2f-springboot-ai-starter`    | **核心装配**:把基座能力(模型、Agent、工具、RAG、技能、声明式服务)组装进 Spring 容器 |
| `i2f-springboot-ai-mcp-server` | **对外提供 MCP 服务**:把本应用工具暴露为 MCP 协议端点                    |
| `i2f-springboot-ai-mcp-client` | **接入外部 MCP 工具**:把远端 MCP 服务包装为 `McpToolProvider`,汇入网关  |

三个模块均以 `i2f.springboot.ai.*` 为配置前缀,全部开关默认开启(按需可关),
Bean 大多带 `@ConditionalOnMissingBean`,允许业务自行覆盖。

```mermaid
flowchart TD
    subgraph CORE["i2f-springboot-ai-starter(核心装配)"]
        A["HitlAgent / 模型 / 工具 / RAG / 技能 / 声明式服务"]
    end
    subgraph SERVER["i2f-springboot-ai-mcp-server(生产侧)"]
        B["本地工具暴露为 MCP 协议端点"]
    end
    subgraph CLIENT["i2f-springboot-ai-mcp-client(消费侧)"]
        C["远端 MCP 包装为 McpToolProvider"]
    end

    A --> B
    A --> C
    C -->|"汇入 ContextMcpToolGatewayManager"| A
```

## i2f-springboot-ai-starter 装配清单

| 装配类                                          | 装配内容                                                                                                                                               | 关键配置键                                                                         |
|----------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------|
| `AiCommonAutoConfiguration`                  | `IJsonSerializer`(Jackson)、`JsonSchemaAnnotationResolver`                                                                                          | `ai.enable` / `ai.json-serializer.*` / `ai.json-schema-annotation-resolver.*` |
| `AiAgentAutoConfiguration`                   | `ContextHitlRuntimeContext`(容器解析依赖)、`HitlAgent` Bean                                                                                               | `ai.agent.enable` / `ai.agent.runtime-context.*` / `ai.agent.hitl.*`          |
| `AiModelAutoConfiguration`                   | 三个模型 Bean:rest-openai(默认开启)、dashscope、openai;**先启用者胜**                                                                                             | `ai.model.rest-openai.*` / `ai.model.dashscope.*` / `ai.model.openai.*`       |
| `AiRagsAutoConfiguration`                    | embedding / store / docs-store / worker / tools / 各类 reader / memory                                                                               | `ai.rags.*`                                                                   |
| `AiSkillsAutoConfiguration`                  | `SkillsTools`;启动后每 30s 扫描文件系统技能                                                                                                                    | `ai.skills.*`                                                                 |
| `AiToolsAutoConfiguration`                   | `ContextAppMcpToolProvider`、`ContextMcpToolGatewayManager`、`ContextAppToolManager`、`DynamicToolLoaderTools`、`DelegatingInvokeTools`、`RecycleTools` | `ai.tools.*`                                                                  |
| `GroovyDynamicToolProvider`                  | 扫描 `./tools` 目录 `.groovy` 脚本(15s 刷新)注册为动态工具                                                                                                        | `ai.tools.groovy-dynamic-tools.enable`                                        |
| `HitlServiceProxyInterfaceAutoConfiguration` | 扫描 `@AiService` 接口注册为 Bean(惰性,bean 名 = 接口名首字母小写)                                                                                                   | `ai.proxy.*`(默认扫描 `**.ai.**` / `**.service.**`)                               |

装配顺序:`AiCommon` → `AiAgent` → `AiModel` → 其余;
`AiToolsAutoConfiguration` 的 `@AutoConfigureOrder(5000)` 保证工具装配晚于模型/Agent。

```mermaid
flowchart LR
    A["AiCommonAutoConfiguration<br/>(序列化 / Schema 解析)"] --> B["AiAgentAutoConfiguration<br/>(运行时上下文 / HitlAgent)"]
    B --> C["AiModelAutoConfiguration<br/>(模型,先启用者胜)"]
    C --> D["AiRags / AiSkills / AiTools / 声明式服务等"]
```

## i2f-springboot-ai-mcp-server

| 组件             | 配置键                                     | 说明                                                                                |
|----------------|-----------------------------------------|-----------------------------------------------------------------------------------|
| 暴露规则           | `ai.mcp.server.provider.*`              | `default-expose` + `rules`(pattern / include-tags / exclude-tags,[09](09-mcp.md)) |
| official v2024 | `ai.mcp.server.official.v2024.stream.*` | `server-name/server-version`;springweb 传输(默认开启);bearer-token 白名单                  |
| official v2026 | `ai.mcp.server.official.v2026.stream.*` | 无状态协议;`instructions`(server/discover 说明);`tool-list.ttl-ms` 缓存                    |
| simple         | `ai.mcp.server.simple.*`                | HMAC 认证(`app-list` / `hmac-name` / 过期窗口);springweb 默认开启,netty 独立端口可选              |

## i2f-springboot-ai-mcp-client

| 组件             | 配置键                                                                            | 说明                                                                                                 |
|----------------|--------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|
| simple         | `ai.mcp.client.simple.instances`                                               | HMAC 客户端实例列表                                                                                       |
| official v2024 | `ai.mcp.client.official.v2024.stream.instances` / `...solon.instances`、`stdio` | stream(streamable 通道)、solon(官方 SDK,STDIO/SSE/STREAMABLE/STREAMABLE_STATELESS)、stdio 进程             |
| official v2026 | `ai.mcp.client.official.v2026.stream.instances`                                | 无状态客户端                                                                                             |
| creator        | `ai.mcp.client.creator.mcp-servers`                                            | 声明式创建,**兼容 Claude Desktop mcp.json**;类型 `http / simple / stdio`;也读 `./mcp/mcp.json` 或 classpath 资源 |

客户端实例产出的 `McpToolProvider` Bean 被 `ContextMcpToolGatewayManager` 收集,
Agent 即可调用外部工具;实例支持 `tag-rules`(按名称通配补打标签)与自定义 `headers`。

## 配置样例

完整可参考配置在各模块 `src/main/resources/sample/`:

- `i2f-springboot-ai-starter`:application-ai.yml(agent/model/rags/skills/tools/proxy 全量键);
- `i2f-springboot-ai-mcp-server`:application-ai-mcp-server.yml、mcp-server.json;
- `i2f-springboot-ai-mcp-client`:application-ai-mcp-client.yml。

## 最小装配示例

```yaml
i2f:
  springboot:
    ai:
      model:
        rest-openai:
          base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
          api-key: ${AI_API_KEY}
          model: qwen-plus
```

引入 `i2f-springboot-ai-starter` 后,注入 `HitlAgent` 即可开始对话([../readme.md](../readme.md) 最小上手);
再引入 `ai-mcp-server` / `ai-mcp-client` 即获得 MCP 双向能力。
