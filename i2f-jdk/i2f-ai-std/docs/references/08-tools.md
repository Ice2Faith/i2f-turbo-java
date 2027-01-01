# 08 工具体系

## 统一契约:ToolManager 屏蔽调用细节

框架(Agent 引擎)从不关心工具是"本地方法"还是"远程服务",
**只依赖一个契约** `ToolManagerContract`:

```java
List<ToolDefinition> listTools();          // 列出工具定义

boolean support(ToolBaseCallRequest req);  // 是否支持该调用

Object callTool(ToolBaseCallRequest req);  // 执行调用
```

`ToolManager` 只是该契约的标记接口(供框架/装配使用)。

| 工具形态 | 实现                                                                                                               | 调用细节               |
|------|------------------------------------------------------------------------------------------------------------------|--------------------|
| 本地工具 | `ToolRawDefinition`(绑定 Java 方法/对象,由 `ToolRawHelper` 从 `@Tool` 注解解析)→ 本地 `ToolManager`(`ContextAppToolManager` 等) | 进程内反射调用            |
| 远程工具 | `McpToolProvider`(`getName/getDescription` + 契约)→ **MCP 网关 `AbstractMcpToolGatewayManager`**(见 [09](09-mcp.md))  | 网关前缀路由转发到远端 MCP 服务 |

**这就是网关存在的目的**:把远程工具伪装成普通 `ToolManager`,
Agent 侧**零改动**即可把工具集从本地切换到远程(或混用)。

## 工具定义与标签

- `ToolDefinition`:名称、描述、参数 JSON Schema、`tags`(标签集合);
- `@Tool` / `@ToolParam` 注解 + `JsonSchemaAnnotationResolver` 从 Java 方法/类解析出定义;
- `ToolRawDefinitionsProvider`:批量提供本地原始工具定义(如 Groovy 动态工具)。

标签 `AiTags` 决定工具被如何对待([06](06-approval.md)):审批放行、暴露过滤、LRU 策略等。

## 定义自己的工具(注解方式)

工具类 + `@Tools` / `@Tool` / `@ToolParam` 三个注解即可声明工具:

```java

@Tools(tags = {AiTags.AUTO_VALUE})      // 类级:标签附加到类下全部工具
public class CalcTools {

    @Tool(description = "add two numbers")  // value 缺省:工具名取方法名
    public int add(@ToolParam(value = "a", description = "first number") int a,
                   @ToolParam(value = "b", description = "second number") int b) {
        return a + b;
    }
}
```

- `@Tool`(方法级):`value` 缺省时工具名取方法名;`description` 必填;`tags` 附加工具标签;
- `@ToolParam`(参数级,亦可标注字段):`value` 缺省时参数名取形参名;`require` 默认 false;`description` 必填;
- `JsonSchemaAnnotationResolver` + `JsonSchema.getFunctionJsonSchema` 把方法签名自动转成
  OpenAI function 风格的 JSON Schema(`{name, description, parameters}`);
- 调用时 `ToolRawHelper.invokeTool` 把模型传入的 JSON 参数按形参类型智能转换(日期、POJO 等)后反射调用;
- 非 Spring
  场景手动解析:`ToolRawHelper.parseTools(JsonSchemaAnnotationResolver.INSTANCE, bean)` → `Map<String, ToolRawDefinition>`。

## 定义自己的工具(编程式,非注解)

不依赖本地方法时(如 lambda、运行时动态构造),用 `ToolRawDefinitionBuilder` 直接构建:

```java
ToolRawDefinition def = ToolRawDefinitionBuilder.create()
        .name("add")
        .description("add two numbers")
        .addParameter(p -> {
            p.setName("a");
            p.setDescription("first number");
            p.setType(Integer.class);
        })
        .addParameter(p -> {
            p.setName("b");
            p.setDescription("second number");
            p.setType(Integer.class);
        })
        .addTags(AiTags.AUTO_VALUE)
        .callback(args -> {
            int a = (Integer) args[0];
            int b = (Integer) args[1];
            return a + b;
        })
        .build();
```

- 链式 API:`name / description / parameters / addParameter / tags / addTags / callback / build`;
- `callback` 为 `ToolCallCallback`(`Object call(Object... args)`),参数按声明顺序传入;
- `build()` 内部经 `JsonSchema.getFunctionJsonSchema` 生成 Schema,并绑定
  `ToolRawDefinitionMethod`(bindTarget 为 null),与注解工具完全同构。

**注册进工具集**:

- SpringBoot:实现 `ToolRawDefinitionsProvider`(`List<ToolRawDefinition> getTools()`)并声明为 Bean,
  容器扫描时自动并入工具集(与 Groovy 动态工具同机制);
- 纯 Java:`ListableAppToolManager` 持有工具列表,`manager.getTools().add(def)` 注册,
  再把该 manager 作为 `runtime.toolManager`。

## SpringBoot Bean 自动发现

starter(`AiToolsAutoConfiguration`,默认启用)把 Spring 容器变成工具源:

- 装配 `ContextAppToolManager`(context = `SpringContext(applicationContext)`,序列化用 Jackson);
- `listTools` 时经 `SpringContext` 枚举容器内全部 Bean,
  凡是方法带 `@Tool` 的 Bean **自动发现为工具**,无需手动注册(Bean 本身需是 `@Component` / `@Service` / `@Bean`);
- 默认 `ToolManager` 是 MCP 网关 `ContextMcpToolGatewayManager`,
  本地注解工具经 `ContextAppMcpToolProvider`(name=`app_context`)并入网关,与远程工具同表路由([09](09-mcp.md));
- 覆盖方式:提供自定义 `ToolManager` Bean(`@ConditionalOnMissingBean` 语义)即可替换。

## Groovy 动态工具

starter 内置 `GroovyDynamicToolProvider`(`i2f.springboot.ai.tools.groovy-dynamic-tools.enable=true`
且 classpath 含 groovy 时生效),实现不改代码、不重启地增改工具:

- 启动后台守护线程,**每 15s** 扫描工作目录 `./tools` 下 `*.groovy` 文件;
- 按文件 `lastModified` 判断变化,变化才重新解析:读脚本 → `GroovyScript.parseAsClass` → 实例化 →
  `autowireBean(obj)`(**注入 @Autowired/@Value 依赖**)→ `initializeBean(obj, 文件名)`(@PostConstruct 回调);
- 解析出的 `ToolRawDefinition` 并入容器工具集,与注解工具一同参与工具列表;
- 写法与 Java 注解工具相同,且**可直接使用 Spring 环境**做依赖注入;
  模板见 starter 自带的 `i2f-springboot-ai-starter/tools/EchoTool.groovy.sample`(复制为 `tools/EchoTool.groovy` 即生效)。

```groovy
import i2f.ai.std.tags.AiTags
import i2f.ai.std.tool.annotations.Tool
import i2f.ai.std.tool.annotations.Tools
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext

@Tools(tags = [AiTags.AUTO_VALUE])
class MyGroovyTool {
    @Autowired
    private ApplicationContext applicationContext

    @Tool(description = "count beans in spring container")
    String beanCount() {
        return String.valueOf(applicationContext.getBeanDefinitionCount())
    }
}
```

## 工具阶段(每轮)

1. `listTools` 列出当前可见工具;
2. `ToolContributor` 插件追加工具(动态工具加载器等);
3. `ToolFilter` 链过滤/裁剪(LRU 裁剪等);
4. **保护名单保底**:关键工具不可被过滤掉。

```mermaid
flowchart LR
    A["listTools 列出当前可见工具"] --> B["ToolContributor 插件追加工具"]
    B --> C["ToolFilter 链过滤/裁剪(LRU 等)"]
    C --> D["保护名单保底"]
    D --> E[本轮工具列表就绪]
```

## 执行

`HitlToolCallExecutor` 负责执行策略:

| 特性    | 说明                                                           |
|-------|--------------------------------------------------------------|
| 并行/串行 | `enableParallelToolCalls` 控制;`toolPool` 线程池(默认共享池)           |
| 超时    | `toolCallMaxWaitTimeoutSeconds`,超时回填占位结果                     |
| 失败熔断  | 同参数连续失败达 `maxSingleToolSameArgumentFailureCount`(默认 3)后熔断该调用 |
| 单轮限额  | 单轮工具调用数上限 `maxSingleToolCallCount`(默认 20)                    |
| 全轮限额  | 累计工具调用数上限 `maxToolCallCount`(默认 300,超限进入 `limited`)          |

```mermaid
flowchart TD
    A[模型发起工具调用] --> B["HitlToolCallExecutor"]
    B --> C{"并行执行?"}
    C -->|"enableParallelToolCalls=true"| D["toolPool 线程池并行执行"]
    C -->|"否"| E[调用线程串行执行]
    D --> F{"超时?"}
    E --> F
    F -->|"是"| G[回填超时占位结果]
    F -->|"否"| H["经 ToolCallAround 链执行"]
    H --> I{"同参数连续失败?"}
    I -->|"达到失败上限"| J[熔断该调用]
    I -->|"否"| K["结果经 codec 回填历史"]
```

## 工具执行上下文(ToolCallContextHolder)

`ToolCallContextHolder`(静态 `ThreadLocal<Map>` + 读写锁)让工具**无需声明额外参数**即可拿到线程上下文:

- 引擎驱动会话时 `prefillToolCallContextHolder` 预置 4 个键:

| 常量                               | key        | 内容                       |
|----------------------------------|------------|--------------------------|
| `HitlAgent.HOLDER_KEY_REQUEST`   | `request`  | `HitlRequest` 视图(消息列表副本) |
| `HitlAgent.HOLDER_KEY_CTX`       | `ctx`      | `HitlAgentContext` 控制面   |
| `HitlAgent.HOLDER_KEY_MODEL_REQ` | `modelReq` | `AiRequest` 模型请求         |
| `HitlAgent.HOLDER_KEY_SESSION`   | `session`  | `HitlAgentSession` 会话    |

- **线程传播**:工具可能在线程池并行执行(`enableParallelToolCalls`),
  `HitlToolCallExecutor` 在提交前 `copyOf()` 快照,工具线程内 `replaceAs(contextMap)` 恢复,执行后 `finally clear()`;
- 工具内获取:

```java

@Tool(description = "current session run status")
public String sessionStatus() {
    HitlAgentSession session = ToolCallContextHolder.get(HitlAgent.HOLDER_KEY_SESSION);
    return session == null ? "no session" : session.getRunStatus();
}
```

- 常用 API:`put / get / getOr / remove / clear / copyOf / replaceAs / compute`;
- 自定义键亦可:如 `SessionRecordTools` 借 holder 存会话级记录,
  只需保证值可序列化即可获得 Simple MCP 远程透传能力(见下)。

## Simple MCP 远程上下文透传

远程工具通过 Simple MCP 调用时,holder 上下文会**跨进程透传**,
远端工具像本地一样访问会话;完整机制、序列化限制与 jumpError 踩坑见 [09](09-mcp.md)。

## LRU 裁剪与语义推荐

工具太多会挤占上下文,`LruToolFilter`(内置,order=1000)负责:

- `enableLruTools = true`、`maxLruToolsCount`(默认 20):按使用频度裁剪;
- 保底策略:头部保留 `MIN_LRU_KEEP_HEAD_COUNT = 3` 个 + 保留 25% 比例;
- 语义推荐:`enableLruToolRecommend` + `embeddingCache`,按用户意图推荐
  `lruToolRecommendCount`(默认 5)个工具名;
- 裁剪/推荐结果经 `echo_lru_tools` 事件回显。

## 动态工具加载(DynamicToolLoaderTools)

模型可**在对话中自己加载工具**,四个工具:

| 工具                          | 作用                       |
|-----------------------------|--------------------------|
| `tools_provider_list`       | 列出可用的工具提供者               |
| `list_tools_from_providers` | 列出某提供者的工具                |
| `search_tools`              | 按语义搜索工具(可配合 `RagWorker`) |
| `load_tools_by_names`       | 按名加载工具到当前会话              |

- 加载集保存在会话上下文 `CONTEXT_KEY_LOADED_TOOLS`;
- 加载说明文本经 `TOOL_DYNAMIC` 槽位注入提示词([05](05-prompt.md));
- 新加载工具下一轮起参与工具列表。

## 委托调用(enableDelegateCall,默认 true)

让模型通过 `invoke_tool` **委托执行任意已加载工具**:

- `HitlDelegateCallSupport` 负责封包/解包:调用经 `invoke_tool` 转发到 `ToolManager`;
- 参数以 ordered JSON 序列化,保证顺序稳定;
- `delegateFixedToolNames` 指定固定委托工具名(不参与动态裁剪);
- 被委托工具注入的 system 槽位被收集进尾消息 `system-reminders`,使远端说明文本对模型可见;
  这正是"动态内容走尾消息、头部保 KV Cache"优化的落点([05](05-prompt.md))。

## 结构化输出

`enableStructureResult = true` + `structureResultType`:

- 模型通过指定的结果工具产出结构化结果;
- 结果存入 `session.structureResult`,并发出事件;
- 无工具调用时若存在结构化结果则自动续跑一轮,产出最终回复。

## 其他内置工具

| 工具                          | 作用                                                     |
|-----------------------------|--------------------------------------------------------|
| `SkillsTools`               | 技能:搜索/文档/资源/运行脚本                                       |
| `RagTools`                  | RAG 检索                                                 |
| `MemoryTools`               | 记忆读写                                                   |
| `RecycleTools`              | 长内容回收(`ref://`)                                        |
| `DelegatingInvokeTools`     | 委托执行入口                                                 |
| `GroovyDynamicToolProvider` | SpringBoot:扫描 `./tools` 目录 `.groovy` 脚本(15s 刷新)注册为动态工具 |
