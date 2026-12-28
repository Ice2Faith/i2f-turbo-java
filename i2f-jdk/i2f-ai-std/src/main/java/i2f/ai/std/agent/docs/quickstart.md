# HitlAgent 快速上手

> 包路径：`i2f.ai.std.agent`（模块 `i2f-jdk/i2f-ai-std`）
> 深入设计见 [framework.md](./framework.md)，需求与设计说明见 [plan.md](./plan.md)。

---

## 1. 前置条件

- JDK 8 及以上；
- 依赖模块 `i2f-jdk/i2f-ai-std`（本框架位于其中）；
- 一个可用的 `AiModel` 实现（例如 `i2f-ai-rest-openai` 的 `HttpOpenAiAiModel`；需要打字机输出时使用
  `HttpOpenAiStreamAiModel`，其实现 `StreamAiModel`）；
- 一个 `ToolManager` 实现（例如 `ContextAppToolManager`），用于工具发现与执行；
- 可选：`RagWorker`（embedding 模型，用于技能/工具语义推荐与主动 RAG）、`SkillsTools`（技能清单）。

本框架不绑定任何三方库，模型、工具与运行期依赖的装配方式由使用方决定。

---

## 2. 最小装配

运行期依赖统一由 `HitlRuntimeContext` 提供。下面使用字段式默认实现 `DefaultHitlRuntimeContext` 手动装配：

```java
import i2f.ai.rest.openai.model.HttpOpenAiAiModel;
import i2f.ai.rest.openai.rag.HttpOpenAiRagEmbeddingModel;
import i2f.ai.std.agent.HitlAgent;
import i2f.ai.std.agent.runtime.impl.DefaultHitlRuntimeContext;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.rag.impl.InMemoryRagDocumentsStore;
import i2f.ai.std.rag.impl.InMemoryRagEmbeddingStore;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.impl.ContextAppToolManager;
import i2f.ai.std.tool.schema.JsonSchemaAnnotationResolver;
import i2f.context.impl.ListableNamingContext;
import i2f.context.std.IContext;
import i2f.serialize.str.json.impl.Json2Serializer;

IContext context = new ListableNamingContext();

// 1. 工具管理器与工具 bean（示例使用 ContextAppToolManager，工具类注册为 context bean）
ContextAppToolManager toolManager = new ContextAppToolManager();
toolManager.

setContext(context);
toolManager.

setAnnotationResolver(new JsonSchemaAnnotationResolver());
        toolManager.

setJsonSerializer(new Json2Serializer());
        context.

addBean("toolManager",toolManager);
// 例如：context.addBean("datetimeTools", new DatetimeTools());

// 2. 模型（以 OpenAI 兼容接口为例）
HttpOpenAiAiModel model = new HttpOpenAiAiModel();
model.

setBaseUrl(System.getenv("DASHSCOPE_OPENAI_URL"));
        model.

setApiKey(System.getenv("DASHSCOPE_API_KEY"));
        model.

setModel("deepseek-v4.1-flash-1017");

// 3. （可选）RAG / 技能能力：不配置时技能注入与语义推荐自动跳过
RagWorker ragWorker = new RagWorker();
HttpOpenAiRagEmbeddingModel embeddingModel = new HttpOpenAiRagEmbeddingModel();
embeddingModel.

setBaseUrl(System.getenv("DASHSCOPE_OPENAI_URL"));
        embeddingModel.

setApiKey(System.getenv("DASHSCOPE_API_KEY"));
        embeddingModel.

setModel("qwen3.7-text-embedding-flash");
ragWorker.

setModel(embeddingModel);
ragWorker.

setStore(new InMemoryRagEmbeddingStore());
        ragWorker.

setDocumentsStore(new InMemoryRagDocumentsStore());

SkillsTools skillsTools = new SkillsTools();
skillsTools.

setContext(context);
skillsTools.

setSkillDefinitionSupplier(() ->SkillsHelper.

scanFileSystemSkills());

// 4. 运行期依赖上下文 + Agent
DefaultHitlRuntimeContext runtime = new DefaultHitlRuntimeContext();
runtime.

setModel(model);
runtime.

setToolManager(toolManager);
runtime.

setRagWorker(ragWorker);
runtime.

setSkillsTools(skillsTools);

HitlAgent agent = new HitlAgent();
agent.

setRuntimeContext(runtime);
```

也可以使用基于 `IContext` 的容器解析实现 `ContextHitlRuntimeContext`，按类型从容器中获取
`AiModel`、`ToolManager`、`RagWorker`、`SkillsTools`、`IJsonSerializer`、`RagEmbeddingCache` Bean：

```java
import i2f.ai.std.agent.runtime.impl.ContextHitlRuntimeContext;

// 需要把模型/工具等按类型注册进 context
HitlAgent agent = new HitlAgent();
agent.

setRuntimeContext(new ContextHitlRuntimeContext(context));
```

如需引用回收（`ref://`）或动态工具加载能力，还需把内置工具注册进 `ToolManager`（基座不会自动装载）：

```java
import i2f.ai.std.tools.core.DynamicToolLoaderTools;
import i2f.ai.std.tools.core.RecycleTools;

// 引用回收工具：ref_content
context.addBean("recycleTools",new RecycleTools());
// 动态工具发现/加载工具：tools_provider_list / list_tools_from_providers / search_tools / load_tools_by_names
        context.

addBean("dynamicToolLoaderTools",new DynamicToolLoaderTools(toolManager));
```

> 提示：默认 `toolPool` 为进程级共享工具线程池 `HitlAgent.SHARED_TOOL_POOL`（非 daemon 线程）；独立进程退出前可调用
> `HitlAgent.SHARED_TOOL_POOL.shutdown()`（或通过 `runtime.setToolPool(customPool)` 注入自定义线程池 / 直接
`System.exit`）。

### 2.1 运行期上下文实现与解析规则

| 实现类                            | 说明                                                                                                                                                                                                                                                                                                                                                                       |
|--------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `DefaultHitlRuntimeContext`    | 字段式实现：`setModel` / `setToolManager` / `setRagWorker` / `setSkillsTools` / `setJsonSerializer` / `setToolPool` / `setEmbeddingCache` / `setPlugins`；`jsonSerializer` 默认 `Json2Serializer`，`toolPool` 默认 `HitlAgent.SHARED_TOOL_POOL`，`embeddingCache` 为 null 时回退 `RagEmbeddingCache.sharedEmbeddingCache()`，`plugins`（`IHitlPluginRegistry`）默认 `HitlPluginRegistry.EMPTY` |
| `ContextHitlRuntimeContext`    | 按类型从 `IContext` 解析依赖（`plugins()` 返回 `ContextHitlPluginRegistry` 动态注册表，每次查询容器中全部 `HitlAgentPlugin` Bean，`context` 为 null 时为空注册表）；`jsonSerializer` 未注册回退 `Json2Serializer`，`embeddingCache` 未注册回退 `RagEmbeddingCache.sharedEmbeddingCache()`，`toolPool` 默认共享线程池                                                                                                            |
| `DelegatingHitlRuntimeContext` | 委托包装器：以父上下文为基础，仅覆盖非空字段；提供链式 `withModel` / `withToolManager` / `withRagWorker` / `withSkillsTools` / `withJsonSerializer` / `withToolPool` / `withEmbeddingCache` / `withPlugins`；`plugins()` 返回父注册表与子注册表按 `IHitlPluginRegistry.merge`（参数为 `IHitlPluginRegistry...`）合并后的不可变注册表（子注册表为 null 时直接委托父）                                                                         |

解析规则：`agent.resolveRuntime(session)` 优先返回 `session.getRuntimeContext()`，为空则返回 `agent.getRuntimeContext()`（为
null 时懒创建 `DefaultHitlRuntimeContext`）。
请求级隔离的典型写法是在创建 Session 后以 Agent 上下文为父上下文构建委托覆盖：

```java
import i2f.ai.std.agent.runtime.impl.DelegatingHitlRuntimeContext;

HitlAgentSession session = agent.createSession(new HitlRequest().user("你好"), new HitlAgentContext());
DelegatingHitlRuntimeContext sessionRuntime = new DelegatingHitlRuntimeContext(agent.resolveRuntime(session))
        .withModel(requestModel)
        .withToolManager(requestToolManager);
session.

setRuntimeContext(sessionRuntime);
```

Spring Boot 场景由 `i2f-springboot-ai-starter` 的 `AiAgentAutoConfiguration` 自动配置：

- `i2f.springboot.ai.agent.enable`（默认 `true`）为总开关；
- `i2f.springboot.ai.agent.runtime-context.enable`（默认 `true`）：容器中无其他 `HitlRuntimeContext` 时注册
  `ContextHitlRuntimeContext(new SpringContext(applicationContext))`；
- `i2f.springboot.ai.agent.hitl.enable`（默认 `true`）：容器中无其他 `HitlAgent` 时注册 `HitlAgent` 并挂载可选的
  `HitlRuntimeContext` Bean。

### 2.2 插件扩展（可选）

HitlAgent
的提示词注入、消息阶段钩子与编解码、历史压缩策略、模型调用钩子与环绕、工具过滤与调用环绕、工具审批策略等均通过 `HitlAgentPlugin`
扩展（完整机制见 [plugin.md](./plugin.md)）。插件可在四个位置注册，合并优先级由低到高依次为：

1. 内置插件（`HitlBuiltinPlugins`）与旧 API 适配器（`HitlLegacyAdapterPlugins`）；
2. 容器级：`HitlRuntimeContext.plugins()`，`ContextHitlRuntimeContext` 自动收集容器中全部 `HitlAgentPlugin` Bean（Spring
   Boot 场景只需把插件声明为 Spring Bean）；
3. Agent 级：`agent.plugins(...)`（覆盖）/ `agent.addPlugin(...)`（追加），对本 Agent 的所有会话生效；
4. Session 级：`session.plugins(...)` / `session.addPlugin(...)`，仅对本会话生效，优先级最高。

合并规则：按 `plugin.name()` 合并（`name()` 默认类名），同名后者覆盖前者；同一能力的插件按 `order()` 稳定排序（默认 `0`
，环绕链中越小越靠外层）；`enabled(session)` 默认 `true`，返回 `false` 时本轮跳过。

```java
import i2f.ai.std.agent.plugin.IHitlPluginRegistry;
import i2f.ai.std.agent.plugin.HitlTurnContext;
import i2f.ai.std.agent.plugin.approval.ApprovalPolicy;
import i2f.ai.std.agent.plugin.prompt.PromptContributor;
import i2f.ai.std.agent.plugin.prompt.PromptSection;
import i2f.ai.std.agent.plugin.prompt.PromptSlot;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.Collections;
import java.util.List;

// 示例 1：自定义提示词贡献者，声明 DYNAMIC_TURN 槽位（槽位顺序见 plugin.md §5）
PromptContributor customPrompt = new PromptContributor() {
    @Override
    public String name() {
        return "custom:prompt";
    }

    @Override
    public List<PromptSection> contribute(HitlTurnContext ctx) {
        return Collections.singletonList(PromptSection.of(PromptSlot.DYNAMIC_TURN, "请始终使用中文回答。"));
    }
};
agent.

addPlugin(customPrompt);                 // Agent 级追加（对本 Agent 的所有会话生效）
// 或：session.addPlugin(customPrompt);       // Session 级，仅本会话生效（优先级最高）
// 或：runtime.setPlugins(IHitlPluginRegistry.of(customPrompt)); // 容器级（DefaultHitlRuntimeContext）

// 示例 2：审批策略插件（任意策略返回 true 即需要审批，只能收紧不能放宽）
ApprovalPolicy denyShell = new ApprovalPolicy() {
    @Override
    public String name() {
        return "custom:approval:shell";
    }

    @Override
    public boolean needApproval(HitlTurnContext ctx, ToolCallRequest call, ToolDefinition def) {
        return call != null && "shell".equals(call.getName());
    }
};
agent.

addPlugin(denyShell);
```

旧 API（`HitlPromptInjector`、`toolCallInterceptor`、`toolCallApprovalStrategy`
）仍然可用，基座通过 `HitlLegacyAdapterPlugins` 三个适配器接入插件管线，行为与改造前一致（详见 plugin.md §11）。

---

## 3. 第一个会话：创建 + 追加 + 回显

```java
import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.agent.HitlMessage;
import i2f.ai.std.agent.HitlRequest;

// 创建 Session：只初始化数据面，不触发推理
HitlAgentSession session = agent.createSession(
        new HitlRequest().system("你是一个简洁的助手，回答尽量简短。"),
        new HitlAgentContext()
);

// 注册事件监听（同步、同线程按注册顺序回调）
session.

onEvent(event ->{
String type = event.getType();
// event.getSeq() 为会话内递增序号，event.getData() 为载荷
    System.out.

println("[event#"+event.getSeq() +"] "+type +" => "+event.

getData());
        });

// 统一追加入口：空闲时当前线程同步驱动，直到 finish 或暂停点
        agent.

append(session, new HitlRequest().

user("你好，介绍一下你自己"));

        System.out.

println("runStatus = "+session.getRunStatus());
HitlMessage last = session.last();
if(last !=null&&last.

toAiMessage() !=null){
        System.out.

println(last.toAiMessage().

text());
        }
```

要点：

- `createSession` 的 `request` 可以携带初始 system/user 历史与 `action`；`ctx` 为 `null` 时使用默认配置。
- `createSession` 会生成会话标识 `session.getSessionId()`（32 位小写无连字符 UUID），可用于持久化存储与恢复（见 §12）。
- `append` 是阻塞的：空闲时由调用线程完成整个驱动过程，返回时 `runStatus` 为 `finish`、暂停状态或终止状态。

事件里常用的有：`echo_progress`
（“准备上下文...”/“模型推理中...”/“推理完成”）、`echo_interject`、`echo_dynamic_tool`、`echo_skill`、`echo_system_inject`、`definition_tool`、`echo_lru_tools`、`echo_recycle_map`、`echo_request_payload`
（需开启 `enableEchoRequestPayload`）、`echo_assistant_delta`、`assistant`、`request_tool`、`echo_tool`、`tool`、`action_run_status`、`action_approval_required`、`action_summary_done`、`echo_error`。

提示词装配事件按槽位正序发射（`echo_dynamic_tool` → `echo_skill` → `echo_system_inject`
），且先于工具阶段的 `definition_tool`；`echo_lru_tools` 在工具调用完成之后、模型调用前一步发射（此时 LRU 工具名列表已经
实际调用提升、动态加载、语义推荐后最终确定，payload 为 `session.lruToolNames` 拷贝）；旧 API `promptInjector`
注入的片段由 `PromptInjectorPluginAdapter` 在 `DYNAMIC_TURN` 槽位按片段顺序发射 `echo_system_inject`。

> 打字机效果：当本轮生效的 `model` 实现 `StreamAiModel` 时，模型推理过程中会逐分片发射 `echo_assistant_delta`
> （data = `AssistantMessageChunk`，携带本次增量的 `text` / `thinking` / `toolCallRequestList`），上层 UI
> 按序追加即可实现打字机输出；随后的 `assistant` 事件携带合并后的完整消息，以它为准校对/落库。
>
> 可用 `step` / `currStep` 状态机区分思考（think）与正文（content）分步输出：初始 `step=currStep="start"`，
> 分片包含 `thinking` 时 `currStep="think"`，包含 `text` 时 `currStep="content"`；每次 `currStep != step`
> 时输出分割行（`============` 换行 `currStep ...`，如 `think ...` / `content ...`）并推进 `step`。
> 一般模型先输出 think 再输出正文，因此可按分割行区分哪些是思考内容、哪些是正文内容：
>
> ```java
> final String[] step = {"start"};
> session.onEvent(event -> {
>     if (!HitlAgentEventType.ECHO_ASSISTANT_DELTA.equals(event.getType())) {
>         return;
>     }
>     AssistantMessageChunk chunk = (AssistantMessageChunk) event.getData();
>     String thinking = chunk.getThinking();
>     if (thinking != null && !thinking.isEmpty()) {
>         printStep(step, "think");
>         System.out.print(thinking);
>     }
>     String content = chunk.getText();
>     if (content != null && !content.isEmpty()) {
>         printStep(step, "content");
>         System.out.print(content);
>     }
>     System.out.flush();
> });
>
> // currStep != step 时输出分割行并推进 step
> static void printStep(String[] step, String currStep) {
>     if (currStep.equals(step[0])) {
>         return;
>     }
>     step[0] = currStep;
>     System.out.println();
>     System.out.println("============");
>     System.out.println(currStep + " ...");
> }
> ```

---

## 4. 多轮对话与运行中插话

`runStatus=finish` 后继续追加即可开启下一轮：

```java
if(HitlAgentSession.RunStatus.finish.equals(session.getRunStatus())){
        agent.

append(session, new HitlRequest().

user("再总结成三点"));
        }
```

**运行中插话**：当会话正在由其他线程驱动（`running`）时，调用 `append`
只把消息放入待投递队列并立即返回，不会并发启动第二个驱动循环。消息会在下一个安全边界（轮首，或工具结果回填后）按 FIFO
一次性写入历史，且先发射 `echo_interject` 再入历史：

```java
import i2f.ai.std.model.message.impl.UserMessage;

// 线程 A：长任务驱动（可能阻塞较久）
new Thread(() ->agent.

append(session, new HitlRequest().

user("帮我分析这个目录"))).

start();

// 线程 B：运行中插话，只入队，由线程 A 的驱动者在安全边界消费
agent.

appendMessage(session, HitlMessage.fromAiMessage(new UserMessage("顺便统计一下文件数量")));
```

注意：

- `assistant(tool_calls)` 尚未得到工具结果时不是安全边界，插话会等待工具结果回填后再投递；
- 总结轮（`activeAction=summary` 或历史中存在 `summary` 消息）独占期间不投递插话，直到运行序列结束。

---

## 5. 工具审批（HITL）

默认审批策略为 `AnyTagAllowHitlToolCallApprovalStrategy(auto)`：带 `auto` tag 的工具自动放行，其余需要审批；`def == null`
或工具无 tag 时默认拒绝（fail-closed）。

审批判定优先走插件管线中的 `ApprovalPolicy` 链：多个策略依次询问，任意策略返回 `true` 即需要审批（只能收紧、不能放宽），
策略抛出的异常按 `failOpen()` 处理；管线中没有启用的策略时，回退控制面 `toolCallApprovalStrategy`，仍为空则回退默认策略。
旧 API 的 `toolCallApprovalStrategy` 由 `ApprovalStrategyPluginAdapter`（order 0）适配进链中，行为与改造前一致。

当本轮存在需要审批的调用时，`append` 返回时 `runStatus=approval`，审批表已预置全量条目（需审批 `reject=true`
，无需审批 `reject=false`），同时发射 `action_approval_required`（`toolCalls` + `approvals`
）。外部只需回填拒绝项并调用 `resolveApproval`：

```java
import i2f.ai.std.agent.tool.HitlToolCallApproval;

List<HitlToolCallApproval> rejections = new ArrayList<>();
List<HitlToolCallApproval> prepared = session.getToolCallApprovalList();
if(prepared !=null){
        for(
HitlToolCallApproval approval :prepared){
        if(approval.

isReject()){
// 这里替换为真实人工决策；演示为拒绝并给出原因
HitlToolCallApproval reject = new HitlToolCallApproval();
            reject.

setId(approval.getId());
        reject.

setReject(true);
            reject.

setRejectReason("用户未批准");
            rejections.

add(reject);
        }
                }
                }
// 仅复制 id / reject / rejectReason；传 null 或空列表表示全部批准
                agent.

resolveApproval(session, rejections);
```

也可以直接设置 `session.setToolCallApprovalList(...)` 后调用 `agent.resume(session)`。

自定义策略：

```java
import i2f.ai.std.agent.tool.impl.FullAccessHitlToolCallApprovalStrategy;

HitlAgentContext ctx = new HitlAgentContext();
ctx.

setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy()); // 全部放行
// 或实现 HitlToolCallApprovalStrategy：needApproval(call, def, ctx)
```

被拒绝的调用会得到拒绝占位 `ToolMessage`，不计入同参数失败熔断，且不会破坏 `assistant(tool_calls)` 与 tool 消息的配对。

### 5.1 工具拦截器

控制面 `toolCallInterceptor` 直接拦截 `ToolManager.callTool`，无论是本地方法工具还是 MCP 提供的远端工具，执行入口都统一经过这里：

```java
import i2f.ai.std.agent.tool.HitlToolCallInterceptor;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManagerContract;

HitlAgentContext ctx = new HitlAgentContext();
ctx.

setToolCallInterceptor(new HitlToolCallInterceptor() {
    @Override
    public Object callTool (ToolBaseCallRequest request, ToolManagerContract manager) throws Throwable {
        // 调用前：参数改写 / 权限检查 / 审计
        System.out.println("call tool: " + request.getName());
        // 委托真正的工具管理器执行；也可直接 return 自定义结果短路调用
        return manager.callTool(request);
    }
});
```

- 基座通过 `ToolCallInterceptorPluginAdapter` 将控制面拦截器接入 `ToolCallAround` 链（order `Integer.MAX_VALUE`
  ，位于链最内层、最接近 `manager.callTool`），前置审批判定与执行前的参数校验不可绕过；
- 拦截器为 `null` 时直接调用 `manager.callTool(request)`，行为与未配置一致；
- 如需访问会话数据面，可在拦截器内通过 `ToolCallContextHolder.get(HitlAgent.HOLDER_KEY_SESSION)` 获取；
- 拦截器抛出的异常由执行器捕获，生成 `call tool error! ...` 占位结果，并计入同工具同参数失败熔断；
- 拦截器属于控制面接口字段，不随会话 JSON 快照恢复，恢复会话后需重新注入。

---

## 6. 会话总结暂停与恢复

开启 `enableTruncateHistory`（默认 `true`）且 `enableSummaryHistory`（默认 `true`）时，历史达到 `maxHistoryCount`（默认
30）后会插入 `summary` 消息触发总结（压缩决策由内置插件 `DefaultHistoryCompressPolicy`
产出，引擎统一应用与归档，详见 [plugin.md](./plugin.md) §7）。模型产出总结后历史已被压缩重组，默认会话在 `summary_done`
暂停并发射 `action_summary_done`
。截断/压缩总结及总结重组时被丢弃的消息会深拷贝追加到 `session.historyList`
（可经 `session.historyMessages()` / `session.getHistoryList()` 读取），保证 `historyList + messageList` 为完整会话历史；
控制面 `enableKeepHistoryList` 默认 `true`，自动化场景可置为 `false` 不再归档并释放已有 `historyList`，以节省内存：

```java
while(true){
String status = session.getRunStatus();
    if(HitlAgentSession.RunStatus.approval.

equals(status)){
        // 处理审批（见上节），然后 resolveApproval
        agent.

resolveApproval(session, null); // 示例：全部批准
    }else if(HitlAgentSession.RunStatus.summary_done.

equals(status)){
        // 打印/归档总结：最后一条 assistant 消息即总结内容；此时 messageList 已替换为压缩后的装配结果
        for(
int i = session.getMessageList().size() - 1;
i >=0;i--){
HitlMessage item = session.getMessageList().get(i);
            if(HitlMessage.Type.assistant.

equals(item.getType())){
        System.out.

println(item.toAiMessage().

text());
        break;
        }
        }
        agent.

resume(session); // 基于已重组的历史继续运行
    }else{
            break;
            }
            }
```

自动化场景可在控制面开启 `enableAutoContinueSummary`（默认 `false`）：总结完成且历史重组后不会进入 `summary_done`
暂停，而是直接继续下一轮推理（仍发射 `action_summary_done` 供归档/观测，但不发射 `summary_done` 状态事件）；
线程中断与工具审批暂停仍然会停止驱动。也可直接使用便捷入口 `agent.completeAutoContinue(request)` /
`agent.completeAutoContinue(request, ctx)`（见 §8）：

```java
HitlAgentContext ctx = new HitlAgentContext();
ctx.

setEnableAutoContinueSummary(true);
agent.

append(session, new HitlRequest().

user("继续处理长任务，总结后自动继续完成"));
```

总结轮独占：存在 `summary` 消息或 `activeAction=summary`
期间，待投递队列中的插话不会投递，运行序列进入 `finish` / `limited` / `interrupted` / `error`
后由驱动清空 `activeAction` 并释放。

---

## 7. 结构化输出

启用后，模型在给出最终回答前会收到一条要求调用临时结果工具的指令；基座内部自动续跑，结果存入 `session.structureResult()`：

```java
HitlAgentContext ctx = new HitlAgentContext();
ctx.

setEnableStructureResult(true);
ctx.

setStructureResultType(DateVo .class);
ctx.

setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy());

HitlAgentSession session = agent.createSession(new HitlRequest().system("你是一个简洁的助手。"), ctx);
agent.

append(session, new HitlRequest().

user("现在几点了？"));

// 若过程中有工具审批暂停，循环放行
        while(HitlAgentSession.RunStatus.approval.

equals(session.getRunStatus())){
        agent.

resolveApproval(session, null);
}

HitlStructureResult result = session.structureResult();
System.out.

println(agent.resolveRuntime(session).

jsonSerializer().

serialize(result));
// 形如 {"data":{"year":2026,"month":12,"day":14,"hour":22,"min":4,"sec":19},"success":true,"message":null}
```

要点：

- 临时工具名为 `result_store_<uuid>`，每次结果类型与已生成工具参数类型不匹配时会自动重建；
- 结构化结果工具调用不参与 LRU，也不受单工具限额/失败熔断限制；
- 最终从 `result.getData()` 取值，由调用方（或上层代理）转换为目标类型。

---

## 8. 一次性阻塞调用（`complete`）

适合后端自动化或请求级调用场景，等价于 `createSession + append`：

```java
HitlAgentSession session = agent.complete(
        new HitlRequest().user("用一句话说明什么是 ReAct"),
        new HitlAgentContext()
);

// 若需要审批，会话会停在 approval，同样返回
while(HitlAgentSession.RunStatus.approval.

equals(session.getRunStatus())){
        agent.

resolveApproval(session, null);
}

        System.out.

println(session.getRunStatus());
        System.out.

println(session.last().

toAiMessage().

text());
```

边界说明：若请求中没有非 null 消息，`complete` 不会触发推理，只初始化会话并写入 `request.action`（如有）。

自动化场景还提供总结自动继续便捷入口 `completeAutoContinue`：

```java
// 方式一：默认控制面 + 自动继续总结
HitlAgentSession autoSession = agent.completeAutoContinue(
        new HitlRequest().user("用一句话说明什么是 ReAct")
);

// 方式二：自定义控制面，自动将 enableAutoContinueSummary 置为 true
HitlAgentContext ctx = new HitlAgentContext();
HitlAgentSession autoSession2 = agent.completeAutoContinue(
        new HitlRequest().user("用一句话说明什么是 ReAct"), ctx
);
```

`completeAutoContinue` 仅将总结完成后的 `summary_done` 改为内部自动继续；若过程中遇到需要审批的工具调用（`approval`）
或线程中断/控制面中断开关（`interrupted`）仍会停止并返回，需按前面的审批/恢复流程处理。

---

## 9. 常用配置（`HitlAgentContext`）

| 配置项                                                                                            | 默认值                             | 说明                                                                                                      |
|------------------------------------------------------------------------------------------------|---------------------------------|---------------------------------------------------------------------------------------------------------|
| `enableTools`                                                                                  | `true`                          | 是否启用工具调用与注入                                                                                             |
| `enableParallelToolCalls`                                                                      | `true`                          | 并行执行工具调用（线程池满时由调用线程执行）                                                                                  |
| `toolCallMaxWaitTimeoutSeconds`                                                                | `300`                           | 单轮工具调用最大等待秒数，超时生成占位结果                                                                                   |
| `enableAlignToolCallResultOrder`                                                               | `true`                          | 工具结果按调用序对齐回填，保证事件与消息顺序一致                                                                                |
| `toolCallApprovalStrategy`                                                                     | `null`（默认 `AnyTagAllow(auto)`）  | 工具审批策略                                                                                                  |
| `maxSingleToolCallCount`                                                                       | `20`                            | 单工具调用次数上限（`<=0` 不限制）                                                                                    |
| `maxSingleToolSameArgumentFailureCount`                                                        | `3`                             | 单工具同参数失败次数上限（`<=0` 不限制）                                                                                 |
| `enableEchoRequestPayload`                                                                     | `false`                         | 模型调用前发射 `echo_request_payload`（调试用）                                                                     |
| `enableRecycleToolMessage` / `…LastKeepCount` / `…MinLength`                                   | `true` / `20` / `512`           | 回收历史 tool 结果内容为 `ref://` 引用                                                                             |
| `enableRecycleToolArgument` / `…LastKeepCount` / `…MinLength`                                  | `true` / `20` / `512`           | 回收较早 assistant 的工具调用参数                                                                                  |
| `enableLruTools`                                                                               | `true`                          | 启用 LRU 动态工具裁剪与固定框架工具识别                                                                                  |
| `maxLruToolsCount`                                                                             | `20`                            | LRU 窗口大小（框架固定工具额外保留）                                                                                    |
| `enableLruToolRecommend` / `lruToolRecommendCount`                                             | `true` / `5`                    | 基于 embedding 的工具语义推荐（需 `ragWorker`）                                                                     |
| `enableSkills` / `enableSkillRecommend` / `skillRecommendCount`                                | `true` / `true` / `5`           | 技能清单注入与技能语义推荐（需 `skillsTools` / `ragWorker`）                                                            |
| `enableRags` / `enablePositiveRag` / `positiveRagCount`                                        | `true` / `false` / `3`          | RAG 开关与主动检索                                                                                             |
| `enableTruncateHistory` / `enableKeepHistoryList` / `maxHistoryCount` / `enableSummaryHistory` | `true` / `true` / `30` / `true` | 历史截断与总结（总结开启时到达上限先总结再续跑）；关闭 `enableKeepHistoryList` 后不再归档丢弃消息并释放已有 `historyList`，节省内存                   |
| `enableAutoContinueSummary`                                                                    | `false`                         | 总结完成后自动继续（不暂停 `summary_done`；中断/审批仍暂停，适用于自动化）                                                           |
| `interrupt`                                                                                    | `false`                         | 控制面中断开关（`volatile`）：置 `true` 后在下一次检查点以 `interrupted` 退出并发射 `action_run_status(interrupted)`；每次接口调用前自动重置 |
| `toolCallInterceptor`                                                                          | `null`                          | 工具调用拦截器（`HitlToolCallInterceptor`）：拦截 `ToolManager.callTool`，统一覆盖本地与 MCP 工具；为 `null` 时直接调用 manager      |
| `maxInferCount` / `maxToolCallCount`                                                           | `300` / `300`                   | 全局推理与工具调用上限                                                                                             |
| `enableStructureResult` / `structureResultType`                                                | `false` / `null`                | 结构化输出开关与目标类型                                                                                            |
| `enableMergeTopSystemMessage`                                                                  | `false`                         | 合并置顶所有 system 消息（`<system_scope>` 包裹）                                                                   |
| `custom`                                                                                       | `null`                          | 用户自定义变量                                                                                                 |

---

## 10. 事件监听与状态判断

```java
session.onEvent(event ->{
String type = event.getType();
    if(HitlAgentEventType.ECHO_ERROR.

equals(type)){
        // 驱动/推理异常：data 为 "异常类全名: 消息"；插件隔离异常为 "plugin [name] error on action: 异常类全名: 消息"
        System.err.

println(event.getData());
        }else if(HitlAgentEventType.ACTION_RUN_STATUS.

equals(type)){
        // runStatus 变更，data 为新状态值
        System.out.

println("status => "+event.getData());
        }else if(HitlAgentEventType.ACTION_APPROVAL_REQUIRED.

equals(type)){
        // data 为 Map：toolCalls=List<ToolCallRequest>，approvals=List<HitlToolCallApproval>
        }
        });
```

常用状态判断：

| `runStatus`                         | 处理方式                                                          |
|-------------------------------------|---------------------------------------------------------------|
| `finish`                            | 读取 `session.last().toAiMessage().text()`，等待下一次 `append`       |
| `approval`                          | 回填审批后 `resolveApproval`（或设置审批表后 `resume`）                     |
| `summary_done`                      | 归档/输出总结后 `resume`（默认；开启 `enableAutoContinueSummary` 时自动继续不暂停） |
| `limited` / `interrupted` / `error` | 读取 `errorMessage`（error 时），新输入重新 `append`                     |

### 10.1 控制面中断

控制面 `HitlAgentContext.interrupt` 为 `volatile` 开关，可在其他线程（如事件监听/用户取消按钮）置为 `true` 中断驱动：

```java
HitlAgentContext ctx = session.getContext();
// 外部线程（或事件回调中）触发中断
new

Thread(() ->ctx.

setInterrupt(true)).

start();
```

- 驱动在下一个检查点（ReAct 循环顶部或单轮 `inferRound` 结束后）检测到开关，置 `runStatus=interrupted`
  并发射 `action_run_status(interrupted)` 后退出；
- 每次驱动接口调用前（`createSession`、空闲态 `append` / `appendMessage` / `resume` / `resolveApproval`、`complete` /
  `completeAutoContinue`）会自动将开关重置为 `false`，无需手动复位；
- 运行中插话的 `append` 只入队，不会重置开关，避免清除并发中断信号；
- 线程 `Thread.interrupt()` 与中断开关效果一致，均以 `interrupted` 退出。

---

## 11. 自定义工具访问会话上下文

工具执行线程通过 `ToolCallContextHolder` 可获取当前调用的上下文：

```java
import i2f.ai.std.agent.HitlAgent;
import i2f.ai.std.agent.HitlAgentContext;
import i2f.ai.std.agent.HitlAgentSession;
import i2f.ai.std.tool.ToolCallContextHolder;

HitlAgentSession session = ToolCallContextHolder.get(HitlAgent.HOLDER_KEY_SESSION);
HitlAgentContext ctx = ToolCallContextHolder.get(HitlAgent.HOLDER_KEY_CTX);
```

可读取 `session.getRecycleMap()`、`session.getStructureResult()`、`ctx.getCustom()` 等；`RecycleTools.ref_content`
即通过该方式读取会话回收映射。

---

## 12. 会话持久化（可选）

基座提供会话持久化抽象 `HitlAgentSessionStore`（`i2f.ai.std.agent.store`）与默认文件系统实现
`DefaultHitlAgentSessionStore`，可直接将 `HitlAgentSession` 做 JSON 序列化保存 / 反序列化恢复：

```java
import i2f.ai.std.agent.store.DefaultHitlAgentSessionStore;
import i2f.ai.std.agent.store.HitlAgentSessionStore;

// 创建会话后即可获得 sessionId
HitlAgentSession session = agent.createSession(new HitlRequest().user("你好"), new HitlAgentContext());
String sessionId = session.getSessionId();

// 默认写入 StdConst.RUNTIME_PERSIST_DIR/agent-sessions/{sessionId}/data.json
HitlAgentSessionStore store = new DefaultHitlAgentSessionStore();
store.

store(session);

// 后续（可在另一个进程）按 sessionId 恢复后继续驱动
HitlAgentSession restored = store.load(sessionId); // 不存在或文件为空时返回 null
if(restored !=null){
        agent.

append(restored, new HitlRequest().

user("继续刚才的话题"));
        }
```

说明：

- 默认路径：`runtime/persist/agent-sessions/{sessionId}/data.json`（相对当前工作目录，UTF-8 JSON）；可用
  `new DefaultHitlAgentSessionStore(new File(customDir))` 指定根目录，或注入自定义 `IJsonSerializer`。
- `store(session)` 覆盖写入；`sessionId` 为空时自动生成并回填；`store` / `load` 均校验 `sessionId` 仅允许 `[A-Za-z0-9_-]`
  ，非法值抛 `IllegalArgumentException`（防路径穿越）。`load` 文件不存在、文件为空或反序列化结果为 null 时返回 `null`
  ；读取/反序列化异常包装为 `IllegalStateException`。
- 恢复后可直接调用 `agent.append` / `resume` / `resolveApproval`：`ensureRuntime` 会补齐 `CopyOnWriteArrayList` /
  `ConcurrentHashMap` 容器并懒创建 `mutex` / `eventConsumers` / `pendingMessageActionMap`（事件消费者需重新 `onEvent`
  注册）。
- 不随快照保留：`runtimeContext` / `running` / `mutex` / `eventConsumers` / `pendingMessageActionMap` / `cache`、
  `promptInjector` / `plugins` / `pluginPipeline` / `pluginPipelineDirty`、`ToolRawDefinition` 的绑定字段，
  以及控制面中的接口/Class 字段（`toolCallApprovalStrategy`、`toolCallInterceptor`、`structureResultType`、`custom` 等），
  恢复后如需这些能力请由使用方重新注入配置（会话级 `promptInjector` / `plugins` 同样需重新设置，容器与 Agent 级插件不受影响）；
  `toolList` 快照为接口列表，恢复后可为空，下一轮推理会重新填充。
- 自定义存储：实现 `HitlAgentSessionStore` 的 `store(HitlAgentSession)` 与 `load(String sessionId)`
  即可按自己的方案（数据库 / Redis / 对象存储等）接入持久化与恢复。

---

## 13. 运行独立测试工程

仓库已提供独立冒烟工程 `i2f-tools/i2f-tools-hitl-test`（依赖环境变量 `DASHSCOPE_OPENAI_URL`、`DASHSCOPE_API_KEY`
），可直接体验完整流程：

```powershell
# 建议使用 JDK 8 + 离线 Maven；在仓库根目录执行
$env:JAVA_HOME="C:\Java\jdk1.8.0_201"
$env:Path="C:\Java\jdk1.8.0_201\bin;"+$env:Path

# 1. 安装被依赖模块到本地仓库
& 'C:\home\maven\apache-maven-3.6.3\bin\mvn.cmd' -o -pl i2f-jdk/i2f-ai-std,i2f-jdk/i2f-ai-rest-openai,i2f-jdk/i2f-environment-impl,i2f-jdk/i2f-form,i2f-springboot/i2f-springboot-ops-starter -am -DskipTests install

# 2. 打包测试工程
& 'C:\home\maven\apache-maven-3.6.3\bin\mvn.cmd' -o -f i2f-tools\i2f-tools-hitl-test\pom.xml -DskipTests package

# 3. 运行冒烟 / 回归
java "-Dfile.encoding=UTF-8" -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar chat
java "-Dfile.encoding=UTF-8" -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar structure
java "-Dfile.encoding=UTF-8" -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar persist
# 流式打字机分步输出（step/currStep：start → think → content，输出 ============ 分割行）
java "-Dfile.encoding=UTF-8" -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar stream
# 图形化交互验证（Swing GUI 验证台）
java "-Dfile.encoding=UTF-8" -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar gui
```

`persist` 模式使用固定 `sessionId=fixed-session-structure-001` 验证结构化输出后的序列化 / 加载 / 续跑一致性；
`stream` 模式使用 `HttpOpenAiStreamAiModel` 验证 `echo_assistant_delta` 打字机事件与 `StreamStepPrinter` 的
think / content 分割行（`============` 换行 `currStep ...`）。更多说明见
`i2f-tools/i2f-tools-hitl-test/readme.md`，交互式演示示例见 `agent/test/TestAgent.java.demo`。

---

## 14. 常见问题

1. **调用 `append` 后进程无法退出**：默认 `toolPool` 使用进程级共享线程池 `HitlAgent.SHARED_TOOL_POOL`（非 daemon 线程）；
   进程结束前 `HitlAgent.SHARED_TOOL_POOL.shutdown()`，或通过 `runtime.setToolPool(customPool)` 注入自定义线程池。
2. **模型或工具管理器解析为 null**：使用 `ContextHitlRuntimeContext` 时会按类型从 `IContext` 查找 `AiModel` /
   `ToolManager` / `RagWorker` / `SkillsTools`，请确认对应类型 Bean 已注册；也可改用 `DefaultHitlRuntimeContext` 显式设置。
3. **审批一直循环**：`resolveApproval` 只会恢复一次驱动；若下一轮模型又发起新的需审批调用，会再次进入 `approval`
   ，循环处理时建议像示例一样加上最大轮数保护。
4. **`summary_done` 后没有自动继续**：默认这是预期行为，需要外部 `resume(session)` 显式继续；自动化场景可开启
   `enableAutoContinueSummary` 或使用 `completeAutoContinue(...)` 自动继续，但中断与审批暂停仍然生效。
5. **技能/工具推荐未生效**：检查 `runtime.ragWorker()` 及其 `model`
   是否已配置，以及 `enableSkillRecommend` / `enableLruToolRecommend` 开关；未配置 embedding 时会静默跳过，不会 NPE。
6. **`ref://` 内容取不到**：确认 `RecycleTools` 已注册进 `ToolManager`，且工具调用运行在 Agent
   驱动上下文中（`HOLDER_KEY_SESSION` 存在）。
7. **调试模型输入**：临时设置 `ctx.setEnableEchoRequestPayload(true)`，监听 `echo_request_payload` 查看完整 `AiRequest`。
8. **提示工具调用次数超过限制**
   ：检查 `maxSingleToolCallCount` / `maxSingleToolSameArgumentFailureCount` / `maxToolCallCount`，占位错误文本同样会回填为
   tool 消息。
9. **`runStatus=error`**：读取 `session.getErrorMessage()`，常见原因包括模型返回 null、模型或 `toolManager` 未配置但模型调用了工具等。
10. **控制面中断开关被重置**：`ctx.setInterrupt(true)` 仅在当前驱动序列生效；每次接口调用前（含 `append` / `resume` /
    `resolveApproval` / `createSession`）会自动重置为 `false`，这是预期行为。
11. **插件异常导致 `runStatus=error`**：插件默认 `failOpen()=false`，变换/决策类插件抛出的异常会中止驱动，`errorMessage` 形如
    `java.lang.IllegalStateException: plugin [<name>] failed on <action>: ...`；观察类钩子（消息阶段钩子、`onChunk`
    ）异常会被隔离并以
    `echo_error` 上报（`plugin [<name>] error on action: 异常类全名: 消息`），不会中断驱动。需要忽略插件自身异常时覆盖
    `failOpen()` 返回 `true`；插件只对特定会话/场景生效时检查其 `enabled(session)` 返回值。详见 [plugin.md](./plugin.md)
    §3.5。
