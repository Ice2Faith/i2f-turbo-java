# 14 WEB 与 Native 客户端开发

## 通用底座:与 UI 形态无关

HitlAgent 底座(引擎 + 模型 + 工具 + 审批 + 事件)是纯 Java,**不绑定任何 UI 形态**。
任何客户端只需两件事:

1. 构建 `HitlRuntimeContext`(模型 + 工具管理器);
2. 通过公开入口驱动会话,经**事件回调**渲染结果。

事件是底座与 UI 之间的唯一契约([11](11-observability.md)):增量输出、工具调用、审批请求、
状态变化全部以 `HitlAgentEvent` 发出。因此两种典型形态共用同一套框架知识:
**WEB**(浏览器 + SSE 事件流)与 **Native**(桌面 / 移动 GUI + 事件回调)。

## WEB Agent 开发(通用路径)

架构:浏览器前端 ⇄ SSE 事件流 ⇄ SpringBoot 控制器 ⇄ HitlAgent 底座。

**服务端**:一个 SSE 接口即可串起全部交互:

1. 控制器接收对话请求(JSON),返回 `SseEmitter`;
2. 异步驱动会话:`CompletableFuture` + `ToolCallContextHolder.copyOf()/replaceAs()`
   传播线程上下文([08](08-tools.md));
3. `session.onEvent(...)` 把每个 `HitlAgentEvent` 按 `type` 标注逐条推送到 emitter;
4. 配套接口按需提供:模型列表、附件上传/下载、工具标签、异步任务查询等。

**前端**:订阅事件流,按事件 `type` 分步渲染([11](11-observability.md)):

- 增量打字机(`echo_assistant_delta`)、进度(`echo_progress`)、注入回显(`echo_system_inject` 等);
- 工具调用回显(`echo_tool` / `definition_tool`)与审批确认(`action_approval_required`);
- 状态变化(`action_run_status`)。

**最小实现步骤**:

1. 装配 ai-starter / ai-mcp-client(或直接引用基座)+ 用 `@Tool` 定义业务工具([08](08-tools.md));
2. 实现 SSE 接口:后台线程驱动 + `session.onEvent(...)` 转发到 `SseEmitter`;
3. 前端 `EventSource` 订阅 → 按事件 `type` 渲染。

```mermaid
sequenceDiagram
    participant FE as "浏览器前端"
    participant CTRL as "SpringBoot 控制器(SSE)"
    participant AGENT as "HitlAgent"

    FE->>CTRL: "POST 对话请求(JSON)"
    CTRL->>CTRL: "返回 SseEmitter"
    CTRL->>AGENT: "后台线程驱动(CompletableFuture)"
    AGENT-->>CTRL: "onEvent 回调(echo_assistant_delta 等)"
    CTRL-->>FE: "按 type 逐条推送事件"
    FE->>FE: "按事件 type 分步渲染"
    AGENT-->>CTRL: "runStatus=approval"
    CTRL-->>FE: "action_approval_required"
    FE->>CTRL: "POST 审批决议"
    CTRL->>AGENT: "resolveApproval(session, approvals)"
```

## Java Desktop / Native GUI Agent 开发

桌面 / 移动 GUI 不需要 Web:底座直接内嵌进客户端进程。

**GUI 外壳(任选)**:

- JVM 标准 UI:Swing / JavaFX(JDK 自带);
- Android:JVM 同构,配合 Android SDK 原生 UI;
- 项目 Native 能力:`i2f-native-windows-easyx`(EasyX 窗口 / 绘图 / 鼠标的 JNI 封装)、
  `i2f-graphics-2d/3d`(软件图形)。

**事件驱动 UI**:同一套事件机制直接驱动桌面 UI:

```java
session.onEvent(event ->{
        switch(event.

getType()){
        case ECHO_ASSISTANT_DELTA:
        textArea.

append(event.getData().

toString());   // 增量打字机
        break;
        case ACTION_APPROVAL_REQUIRED:

showApprovalDialog(session);                   // 工具审批弹窗
            break;
                    case ACTION_RUN_STATUS:
        statusBar.

setText(event.getData().

toString()); // 状态栏
        break;
        }
        });
```

**线程模型注意**:单飞驱动下 `append` 会阻塞到本轮结束([01](01-architecture.md)),
GUI 中应**后台线程驱动**,事件回调内回主线程更新 UI
(Swing 用 `SwingUtilities.invokeLater`,Android 用 `runOnUiThread`)。

**审批交互**:`action_approval_required` → 弹窗 → 用户确认后
`agent.resolveApproval(session, approvals)` + `agent.resume(session)`([06](06-approval.md))。

**主要过程**:

1. 选 GUI 外壳(Swing / JavaFX / Android / EasyX 窗口);
2. 构建运行时:模型(`HttpOpenAiAiModel`,[12](12-model-extension.md))
    + 注解工具或 Groovy 动态工具([08](08-tools.md));
3. `createSession` → `onEvent` 绑定 UI → `append` 发消息;
4. 审批 / 暂停交互经 `resolveApproval` / `resume` / `complete`。

```mermaid
flowchart LR
    A["GUI 外壳(Swing / JavaFX / Android / EasyX)"] --> B["后台线程驱动 append"]
    B --> C["onEvent 事件回调"]
    C --> D["回主线程更新 UI(SwingUtilities.invokeLater 等)"]
    D --> E["渲染:增量打字机 / 审批弹窗 / 状态栏"]
    E -->|"resolveApproval / resume 继续"| B
```

## 通用底座能力总结

| 能力        | WEB 形态                     | Native 形态       |
|-----------|----------------------------|-----------------|
| 模型接入      | rest-openai 三家族(HTTP)      | 同左(纯 Java HTTP) |
| 工具        | @Tool 注解 / Groovy / MCP 网关 | 同左              |
| 审批 HITL   | SSE 事件 + 前端按钮              | 事件回调 + 弹窗       |
| 增量输出      | `echo_assistant_delta` 事件  | 同左              |
| 会话压缩 / 插件 | 全自动                        | 全自动             |

核心结论:**UI 只是事件的消费者,Agent 能力全部由底座提供**。
两种形态共用同一套框架知识([01](01-architecture.md)~[13](13-springboot-integration.md) 篇),
底座无需为任何客户端形态做改造。
