# 03 快速上手

> 包路径:`i2f.ai.std.agent`(模块 `i2f-jdk/i2f-ai-std`)
> 设计思想见 [01-architecture](01-architecture.md),框架结构见 [02-framework](02-framework.md)。

## 1. 前置条件

- JDK 8 及以上;
- 依赖模块 `i2f-jdk/i2f-ai-std`(本框架位于其中);
- 一个可用的 `AiModel` 实现(例如 `i2f-ai-rest-openai` 的 `HttpOpenAiAiModel`;需要打字机输出时使用实现
  `StreamAiModel` 的 `HttpOpenAiStreamAiModel`);
- 一个 `ToolManager` 实现(例如 `ContextAppToolManager`),用于工具发现与执行;
- 可选:`RagWorker`(embedding 模型,用于工具 / 技能语义推荐)、`SkillsTools`(技能清单)。

本框架不绑定任何三方库,模型、工具与运行期依赖的装配方式由使用方决定。

## 2. 最小装配(纯 Java)

运行期依赖统一由 `HitlRuntimeContext` 提供。字段式默认实现 `DefaultHitlRuntimeContext` 手动装配:

```java
import i2f.ai.rest.openai.model.HttpOpenAiAiModel;
import i2f.ai.std.agent.HitlAgent;
import i2f.ai.std.agent.runtime.impl.DefaultHitlRuntimeContext;
import i2f.ai.std.tool.impl.ContextAppToolManager;
import i2f.ai.std.tool.schema.JsonSchemaAnnotationResolver;
import i2f.context.impl.ListableNamingContext;
import i2f.context.std.IContext;

IContext context = new ListableNamingContext();

// 1. 工具管理器与工具 bean(工具类注册为 context bean,详见 08-tools)
ContextAppToolManager toolManager = new ContextAppToolManager();
toolManager.setContext(context);
toolManager.setAnnotationResolver(new JsonSchemaAnnotationResolver());
context.addBean("toolManager", toolManager);
// 例如:context.addBean("datetimeTools", new DatetimeTools());

// 2. 模型(以 OpenAI 兼容接口为例)
HttpOpenAiAiModel model = new HttpOpenAiAiModel();
model.setBaseUrl(System.getenv("DASHSCOPE_OPENAI_URL"));
model.setApiKey(System.getenv("DASHSCOPE_API_KEY"));
model.setModel("qwen-plus");

// 3. 运行期依赖上下文 + Agent
DefaultHitlRuntimeContext runtime = new DefaultHitlRuntimeContext();
runtime.setModel(model);
runtime.setToolManager(toolManager);

HitlAgent agent = new HitlAgent();
agent.setRuntimeContext(runtime);
```

也可以使用基于 `IContext` 的容器解析实现 `ContextHitlRuntimeContext`,按类型从容器中获取
`AiModel`、`ToolManager`、`RagWorker`、`SkillsTools`、`IJsonSerializer`、`RagEmbeddingCache` Bean:

```java
import i2f.ai.std.agent.runtime.impl.ContextHitlRuntimeContext;

// 需要把模型/工具等按类型注册进 context
HitlAgent agent = new HitlAgent();
agent.setRuntimeContext(new ContextHitlRuntimeContext(context));
```

> 提示:默认 `toolPool` 为进程级共享工具线程池 `HitlAgent.SHARED_TOOL_POOL`(非 daemon 线程);独立进程退出前可调用
> `HitlAgent.SHARED_TOOL_POOL.shutdown()`(或通过 `runtime.setToolPool(customPool)` 注入自定义线程池 / 直接
> `System.exit`)。

## 3. 最小装配(SpringBoot)

引入 `i2f-springboot-ai-starter`,配置模型:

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

注入即用(自动装配 `HitlAgent`、`HitlRuntimeContext`、`ContextAppToolManager`
,详见 [13-springboot-integration](13-springboot-integration.md)):

```java
@Autowired
private HitlAgent agent;
```

## 4. 第一个会话:创建 + 追加 + 回显

```java
import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.agent.HitlMessage;
import i2f.ai.std.agent.HitlRequest;

// 创建 Session:只初始化数据面,不触发推理
HitlAgentSession session = agent.createSession(
        new HitlRequest().system("你是一个简洁的助手,回答尽量简短。"),
        new HitlAgentContext()
);

// 注册事件监听(同步、同线程按注册顺序回调)
session.onEvent(event -> {
    System.out.println("[event#" + event.getSeq() + "] " + event.getType() + " => " + event.getData());
});

// 统一追加入口:空闲时当前线程同步驱动,直到 finish 或暂停点
agent.append(session, new HitlRequest().user("你好,介绍一下你自己"));

System.out.println("runStatus = " + session.getRunStatus());
HitlMessage last = session.last();
if (last != null && last.toAiMessage() != null) {
    System.out.println(last.toAiMessage().text());
}
```

```mermaid
sequenceDiagram
    participant APP as "业务代码"
    participant AGENT as "HitlAgent"
    participant SESSION as "HitlAgentSession"
    participant MODEL as "AiModel"
    participant UI as "事件消费者"

    APP->>AGENT: "createSession(request, ctx)"
    AGENT->>SESSION: "初始化数据面(生成 sessionId)"
    APP->>SESSION: "onEvent(consumer)"
    APP->>AGENT: "append(session, userMessage)"
    AGENT->>AGENT: "取得单飞锁,驱动循环"
    AGENT->>MODEL: "generate(request)"
    MODEL-->>AGENT: "AssistantMessage"
    AGENT->>UI: "事件回调(echo_assistant_delta / assistant 等)"
    AGENT-->>APP: "返回(runStatus=finish)"
```

要点:

- `createSession` 的 `request` 可以携带初始 system/user 历史与 `action`;`ctx` 为 `null` 时使用默认配置。
- `createSession` 会生成会话标识 `session.getSessionId()`(32 位小写无连字符 UUID),可用于持久化存储与恢复。
- `append` 是阻塞的:空闲时由调用线程完成整个驱动过程,返回时 `runStatus` 为 `finish`、暂停状态或终止状态。
- 打字机效果:当本轮生效的 `model` 实现 `StreamAiModel` 时,模型推理过程中逐分片发射 `echo_assistant_delta`
  (data = `AssistantMessageChunk`,携带本次增量的 `text` / `thinking` / `toolCallRequestList`),上层 UI
  按序追加即可;随后的 `assistant` 事件携带合并后的完整消息,以它为准校对 / 落库。

## 5. 多轮对话与运行中插话

`runStatus=finish` 后继续追加即可开启下一轮:

```java
if (HitlAgentSession.RunStatus.finish.equals(session.getRunStatus())) {
    agent.append(session, new HitlRequest().user("再总结成三点"));
}
```

**运行中插话**:当会话正在由其他线程驱动(`running`)时,调用 `append` 只把消息放入待投递队列并立即返回,
不会并发启动第二个驱动循环。消息会在下一个安全边界(轮首,或工具结果回填后)按 FIFO 一次性写入历史,
且先发射 `echo_interject` 再入历史:

```java
// 线程 A:长任务驱动(可能阻塞较久)
new Thread(() -> agent.append(session, new HitlRequest().user("帮我分析这个目录"))).start();

// 线程 B:运行中插话,只入队,由线程 A 的驱动者在安全边界消费
agent.appendMessage(session, HitlMessage.fromAiMessage(new UserMessage("顺便统计一下文件数量")));
```

## 6. 工具审批(HITL)

默认审批策略为 `AnyTagAllowHitlToolCallApprovalStrategy(auto)`:带 `auto` tag 的工具自动放行,其余需要审批;
`def == null` 或工具无 tag 时默认拒绝(fail-closed)。审批判定优先走插件管线中的 `ApprovalPolicy` 链,
管线中没有启用的策略时回退控制面 `toolCallApprovalStrategy`。

当本轮存在需要审批的调用时,`append` 返回时 `runStatus=approval`,审批表已预置全量条目
(需审批 `reject=true`,无需审批 `reject=false`),同时发射 `action_approval_required`(`toolCalls` + `approvals`)。
外部只需回填拒绝项并调用 `resolveApproval`:

```java
import i2f.ai.std.agent.tool.HitlToolCallApproval;

List<HitlToolCallApproval> rejections = new ArrayList<>();
List<HitlToolCallApproval> prepared = session.getToolCallApprovalList();
if (prepared != null) {
    for (HitlToolCallApproval approval : prepared) {
        if (approval.isReject()) {
            // 这里替换为真实人工决策;演示为拒绝并给出原因
            HitlToolCallApproval reject = new HitlToolCallApproval();
            reject.setId(approval.getId());
            reject.setReject(true);
            reject.setRejectReason("用户未批准");
            rejections.add(reject);
        }
    }
}
// 仅复制 id / reject / rejectReason;传 null 或空列表表示全部批准
agent.resolveApproval(session, rejections);
```

也可以直接设置 `session.setToolCallApprovalList(...)` 后调用 `agent.resume(session)`。
自定义策略:`ctx.setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy())`(全部放行),
或实现 `HitlToolCallApprovalStrategy`。完整机制见 [06-approval](06-approval.md)。

## 7. 常用配置速查(`HitlAgentContext`)

| 配置项                                                                  | 默认值                            | 说明                              |
|----------------------------------------------------------------------|--------------------------------|---------------------------------|
| `enableTools`                                                        | `true`                         | 是否启用工具调用与注入                     |
| `enableParallelToolCalls`                                            | `true`                         | 并行执行工具调用(线程池满时由调用线程执行)          |
| `toolCallMaxWaitTimeoutSeconds`                                      | `300`                          | 单轮工具调用最大等待秒数,超时生成占位结果           |
| `toolCallApprovalStrategy`                                           | `null`(默认 `AnyTagAllow(auto)`) | 工具审批策略                          |
| `maxSingleToolCallCount`                                             | `20`                           | 单工具调用次数上限(`<=0` 不限制)            |
| `maxSingleToolSameArgumentFailureCount`                              | `3`                            | 单工具同参数失败次数上限(`<=0` 不限制)         |
| `enableLruTools` / `maxLruToolsCount`                                | `true` / `20`                  | LRU 动态工具裁剪与窗口大小                 |
| `enableTruncateHistory` / `maxHistoryCount` / `enableSummaryHistory` | `true` / `30` / `true`         | 历史截断与总结                         |
| `enableAutoContinueSummary`                                          | `false`                        | 总结完成后自动继续(自动化场景)                |
| `interrupt`                                                          | `false`                        | 控制面中断开关(`volatile`),每次接口调用前自动重置 |
| `enableStructureResult` / `structureResultType`                      | `false` / `null`               | 结构化输出开关与目标类型                    |
| `maxInferCount` / `maxToolCallCount`                                 | `300` / `300`                  | 全局推理与工具调用上限                     |
| `custom`                                                             | `null`                         | 用户自定义变量                         |

其余配置(回收、技能、RAG、置顶合并等)见 [01-architecture](01-architecture.md) 与 [06-approval](06-approval.md)。

## 8. 事件与状态

```java
session.onEvent(event -> {
    String type = event.getType();
    if (HitlAgentEventType.ECHO_ERROR.equals(type)) {
        System.err.println(event.getData());        // 驱动/推理异常
    } else if (HitlAgentEventType.ACTION_RUN_STATUS.equals(type)) {
        System.out.println("status => " + event.getData());
    } else if (HitlAgentEventType.ACTION_APPROVAL_REQUIRED.equals(type)) {
        // data 为 Map:toolCalls=List<ToolCallRequest>,approvals=List<HitlToolCallApproval>
    }
});
```

| `runStatus`                         | 处理方式                                                         |
|-------------------------------------|--------------------------------------------------------------|
| `finish`                            | 读取 `session.last().toAiMessage().text()`,等待下一次 `append`      |
| `approval`                          | 回填审批后 `resolveApproval`(或设置审批表后 `resume`)                    |
| `summary_done`                      | 归档 / 输出总结后 `resume`(开启 `enableAutoContinueSummary` 时自动继续不暂停) |
| `limited` / `interrupted` / `error` | 读取 `errorMessage`(error 时),新输入重新 `append`                    |

事件全表与典型场景组合见 [11-observability](11-observability.md)。

## 9. 结构化输出与一次性调用

**结构化输出**:`ctx.setEnableStructureResult(true)` + `ctx.setStructureResultType(类型)` 后,模型在给出最终回答前
会收到一条要求调用临时结果工具的指令;基座内部自动续跑,结果存入 `session.structureResult()`(`data` / `success` / `message`)。

**一次性阻塞调用**:`agent.complete(request, ctx)` 等价于 `createSession + append`,适合后端自动化场景;
`agent.completeAutoContinue(request[, ctx])` 额外开启总结自动继续。若过程中遇到需要审批的工具调用
(`approval`)或中断(`interrupted`)仍会停止并返回,需按审批 / 恢复流程处理。

## 10. 冒烟工程

仓库提供独立冒烟工程 `i2f-tools/i2f-tools-hitl-test`(依赖环境变量 `DASHSCOPE_OPENAI_URL`、`DASHSCOPE_API_KEY`),
提供 `chat` / `structure` / `persist` / `stream` / `gui` 五种运行模式,可直接体验完整流程
(对话、结构化输出、会话持久化、流式打字机、Swing GUI 验证台)。构建与运行方式见该工程
`readme.md`,交互式演示示例见 `agent/test/TestAgent.java.demo`。

## 11. 常见问题

1. **调用 `append` 后进程无法退出**:默认 `toolPool` 使用进程级共享线程池(非 daemon 线程);
   进程结束前 `HitlAgent.SHARED_TOOL_POOL.shutdown()`,或注入自定义线程池。
2. **模型或工具管理器解析为 null**:使用 `ContextHitlRuntimeContext` 时按类型从 `IContext` 查找,
   请确认对应类型 Bean 已注册;也可改用 `DefaultHitlRuntimeContext` 显式设置。
3. **审批一直循环**:`resolveApproval` 只恢复一次驱动;若下一轮模型又发起新的需审批调用,会再次进入 `approval`,
   循环处理时建议加上最大轮数保护。
4. **`summary_done` 后没有自动继续**:默认需要外部 `resume(session)` 显式继续;自动化场景可开启
   `enableAutoContinueSummary` 或使用 `completeAutoContinue(...)`。
5. **技能 / 工具推荐未生效**:检查 `runtime.ragWorker()` 及其 `model` 是否已配置,
   以及 `enableSkillRecommend` / `enableLruToolRecommend` 开关;未配置 embedding 时会静默跳过。
6. **`ref://` 内容取不到**:确认 `RecycleTools` 已注册进 `ToolManager`,且工具调用运行在 Agent 驱动上下文中
   (`HOLDER_KEY_SESSION` 存在)。
7. **调试模型输入**:临时设置 `ctx.setEnableEchoRequestPayload(true)`,监听 `echo_request_payload` 查看完整 `AiRequest`。
8. **`runStatus=error`**:读取 `session.getErrorMessage()`,常见原因包括模型返回 null、
   模型或 `toolManager` 未配置但模型调用了工具等。
9. **控制面中断开关被重置**:`ctx.setInterrupt(true)` 仅在当前驱动序列生效;每次接口调用前会自动重置为 `false`,
   这是预期行为。
