# 01 框架设计思想

## 定位

HitlAgent 是一个**会话编排基座**,而不是某个特定 Agent 应用。基座只负责:

- 多轮对话(ReAct 循环)的驱动与状态管理;
- 工具调用、审批、压缩、事件等**协作机制**;
- 模型、工具、存储、前端全部通过**契约注入**,不绑定具体实现。

因此基座同时满足:**模型无关**(换模型不动业务)、**可中断可恢复**(会话可序列化)、
**可插拔**(插件化)、**可观测**(事件流)、**长会话可用**(自动压缩)。

## 三层模型 + 运行期依赖

| 层     | 类型                   | 职责                                                                                    | 生命周期                              |
|-------|----------------------|---------------------------------------------------------------------------------------|-----------------------------------|
| 控制面   | `HitlAgentContext`   | 配置、开关、策略、限额阈值(默认值齐全,见 [06](06-approval.md)/[07](07-compression.md)/[08](08-tools.md)) | 会话创建时注入,可多会话共享                    |
| 数据面   | `HitlAgentSession`   | 单会话全部状态:历史消息、运行态、待投递队列、事件消费者、插件、缓存                                                    | 一个会话一份,可序列化持久化                    |
| 引擎    | `HitlAgent`          | 统一追加驱动、单飞锁、ReAct 循环与协作组件编排                                                            | 进程级复用,无状态                         |
| 运行期依赖 | `HitlRuntimeContext` | 模型、工具管理器、RAG、技能、JSON 序列化、工具线程池、embedding 缓存、插件注册表                                     | 注入,默认 `DefaultHitlRuntimeContext` |

```mermaid
flowchart TD
    A["HitlAgent<br/>(无状态引擎 / 对外门面)"]
    B["HitlAgentContext<br/>(控制面:配置 / 开关 / 限额)"]
    C["HitlAgentSession<br/>(数据面:历史 / 运行态 / 队列)"]
    D["HitlRuntimeContext<br/>(运行期依赖:模型 / 工具 / RAG / 技能)"]

    A -->|"resolveRuntime(session)"| D
    A -->|"createSession(request, ctx)"| B
    A -->|"append / resume / resolveApproval 驱动"| C
    B -->|"会话创建时注入"| C
```

`HitlAgent.resolveRuntime(session)`:Session 指定了运行时上下文则优先使用 Session 的,否则使用 Agent 自身的。

## 运行状态机

| 状态             | 含义        | 进入时机                                   |
|----------------|-----------|----------------------------------------|
| `running`      | 推理/工具执行中  | 驱动循环运行期间                               |
| `finish`       | 本轮正常结束    | 无工具调用、回复完成                             |
| `interrupted`  | 被人工/程序中断  | 设置 `ctx.interrupt` 或外部要求停止             |
| `error`        | 推理异常终止    | 模型/工具异常且未被容错                           |
| `approval`     | 等待工具审批    | 审批门拦截到需人工确认的工具调用([06](06-approval.md)) |
| `limited`      | 达到限额提前终止  | 推理轮数/工具调用数超限                           |
| `summary_done` | 会话总结完成,暂停 | 压缩触发了总结([07](07-compression.md))       |

```mermaid
stateDiagram-v2
    [*] --> running : "append / resume 驱动"
    running --> finish : "无工具调用,回复完成"
    running --> approval : "审批门拦截到需人工确认的调用"
    running --> summary_done : "压缩触发总结"
    running --> limited : "达到推理/工具调用限额"
    running --> error : "模型/工具异常且未被容错"
    running --> interrupted : "ctx.interrupt 置位"
    approval --> running : "resolveApproval 回填"
    summary_done --> running : "resume 续跑"
    finish --> running : "新一轮 append"
    limited --> running : "新一轮 append"
    interrupted --> running : "新一轮 append"
    error --> running : "新一轮 append"
```

## 单飞驱动与待投递队列

所有输入统一走 `append / appendMessage`,消息进入 **FIFO 待投递队列**,
再由**安全边界**投递:

| 会话当前状态                                       | append 行为                              |
|----------------------------------------------|----------------------------------------|
| 空闲(`finish / limited / interrupted / error`) | 入队后**当前线程取得单飞锁同步驱动**,直到下一暂停点或结束        |
| 运行中(`running`)                               | 只入队立即返回,由运行中的驱动者在安全边界按 FIFO 投递(**插话**) |
| 暂停(`approval / summary_done`)                | 带消息的追加只入队不自动续跑;不带消息的追加等价 `resume`      |

**安全边界**:投递必须发生在"最后一条消息不是带 tool_calls 的 assistant 消息"的位置,
避免破坏模型协议一致性。

对外入口:`createSession`(建会话,不触发推理)、`append / appendMessage`(追加)、
`resume`(续跑)、`resolveApproval`(审批决议)、`complete / completeAutoContinue`(总结后完结续跑)。

## ReAct 推理循环

每轮 `inferRound` 流水线:

1. 轮首投递待投递消息;
2. 会话消息转模型消息(经 `MessageCodec`);
3. 构建提示词(插件贡献,[05](05-prompt.md))与工具列表([08](08-tools.md));
4. 调用模型(`invokeModelWithPlugins`,钩子环绕,[04](04-plugins.md));
5. 若产生工具调用:过审批门([06](06-approval.md)) → 执行工具 → 追加工具结果,回到 1;
6. 无工具调用:结构化结果处理 → 历史压缩([07](07-compression.md)) → finish。

限额保护:`maxInferCount`(默认 300,推理轮数)与 `maxToolCallCount`(默认 300,累计工具调用数),
超限进入 `limited`。

```mermaid
flowchart TD
    A([轮首投递待投递消息]) --> B[会话消息转模型消息]
    B --> C[构建提示词与工具列表]
    C --> D[调用模型]
    D --> E{"是否产生工具调用?"}
    E -->|"是"| F[审批门]
    F -->|"放行"| G[执行工具并追加结果]
    G --> A
    F -->|"需审批"| H["暂停(approval),等待人工决议"]
    H -->|"resolveApproval"| G
    E -->|"否"| I[结构化结果处理]
    I --> J[历史压缩]
    J --> K([finish 或 summary_done])
```

## 一致性保障

- **孤儿 tool_calls 裁剪**:历史头部未配对工具结果的消息被裁剪,保证模型协议合法;
- **置顶 system 合并**:`enableMergeTopSystemMessage` 控制将头部多条 system 合并为一条;
- **会话可序列化**:`HitlAgentSession` 全字段可序列化;`runtimeContext` 为 transient,
  恢复时经 `resolveRuntime` 重新注入,`resume` 即可续跑;
- **中断开关**:`ctx.interrupt` 为 volatile,可在任意线程置位,驱动循环在安全点停止。

## 内部协作组件(`internal` 包)

| 组件                        | 职责                                         |
|---------------------------|--------------------------------------------|
| `HitlPluginCoordinator`   | 管线构建(合并优先级)、提示词/工具阶段编排                     |
| `HitlHistoryCompactor`    | 压缩后消息重组、孤儿裁剪、置顶合并                          |
| `HitlToolCallExecutor`    | 并行/串行执行、超时占位、LRU 更新、限额熔断                   |
| `HitlDelegateCallSupport` | `invoke_tool` 委托调用封包/解包([08](08-tools.md)) |
