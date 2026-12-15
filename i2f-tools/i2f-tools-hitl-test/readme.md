# i2f-tools-hitl-test

`HitlAgent` 独立测试工程：用于验证 `i2f-ai-std` 中 `i2f.ai.std.agent.hitl` 的编译与真实模型运行效果。

## 依赖边界说明

- `i2f-jdk/*` 只依赖 JDK 能力与 jdk 模块内既有模块，不引入三方依赖。
- 本测试工程位于 `i2f-tools/` 下，**不纳入** `i2f-tools/pom.xml` 的默认 `modules`，不影响根工程常规构建。
- 通过 `<classifier>fat</classifier>` 直接依赖根工程 `install` 到本地仓库（`C:\home\maven\mvn`）的胖包：
    - `i2f-ai-std`（被测模块）
  - `i2f-ai-rest-openai`（`HttpOpenAiAiModel` / `HttpOpenAiStreamAiModel` / `HttpOpenAiModelStreamApi` / `HttpOpenAiRagEmbeddingModel`）
    - `i2f-environment-impl`（`SystemAdditionalEnvironment`）
    - `i2f-form`（`DialogBoxes`，交互版 `TestAgent` 使用）
    - `i2f-springboot-ops-starter`（`CommandTools` / `DatetimeTools` / `LocalFileTools`）

## 前置：安装依赖到本地仓库

在仓库根目录执行（JDK 8，离线模式）：

```powershell
$env:JAVA_HOME="C:\Java\jdk1.8.0_201"
$env:Path="C:\Java\jdk1.8.0_201\bin;"+$env:Path
& 'C:\home\maven\apache-maven-3.6.3\bin\mvn.cmd' -o -pl i2f-jdk/i2f-ai-std,i2f-jdk/i2f-ai-rest-openai,i2f-jdk/i2f-environment-impl,i2f-jdk/i2f-form,i2f-springboot/i2f-springboot-ops-starter -am -DskipTests install
```

修改 `i2f-ai-std` 后重新验证时，同样重新执行上述 `install`，再重新编译/运行本工程即可。

## 编译与运行

```powershell
# 编译 / 打包（生成可执行胖包 target/i2f-tools-hitl-test.jar）
& 'C:\home\maven\apache-maven-3.6.3\bin\mvn.cmd' -o -f i2f-tools\i2f-tools-hitl-test\pom.xml -DskipTests package

# 非交互冒烟：多轮对话 + 自动工具调用（DatetimeTools）
java -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar chat

# 非交互冒烟：结构化输出（DateVo）
java -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar structure

# 非交互回归：固定 sessionId 的结构化完成后序列化/加载（DefaultHitlAgentSessionStore）
java -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar persist

# 非交互冒烟：流式模型（HttpOpenAiStreamAiModel）+ 打字机 step 分步输出（start → think → content）
java -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar stream

# 图形化交互验证（Swing GUI 验证台，事件流/工具审批/总结恢复/结构化输出/会话保存加载）
java -jar i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar gui

# 也可直接通过主类启动 GUI
java -cp i2f-tools\i2f-tools-hitl-test\target\i2f-tools-hitl-test.jar i2f.ai.std.agent.hitl.test.gui.HitlGuiApp

# 原始交互演示（控制台/弹窗）
java -cp target\classes;<fat jars> i2f.ai.std.agent.hitl.test.TestAgent
```

环境变量（需提前在系统中配置）：

- `DASHSCOPE_OPENAI_URL`
- `DASHSCOPE_API_KEY`

## 运行日志（事件系统标准输出跟踪）

测试工程启动时会通过 `HitlTestLog`
将标准输出/标准错误同时双写到控制台与日志文件，其中事件系统输出统一通过 `HitlTestLog.event(event)` 打印并完整保留事件载荷（不截断）：

- 目录：`StdConst.RUNTIME_TMP_DIR` 即 `runtime/tmp`（相对当前工作目录）下的 `hitl-test/`
- 按日分片文件：`runtime/tmp/hitl-test/hitl-test-yyyy-MM-dd.log`
- 编码 UTF-8，同一天多次运行追加写入，每次运行以 `HitlTest run start/end` 分隔并记录模式
- 事件行格式：`[event#序号][HH:mm:ss.SSS] 事件类型 => 事件载荷`，便于按日期直接 grep 跟踪事件序列
- 事件载荷中的 `apiKey` / `secret` / `password` / `token` 等敏感字段在输出前会脱敏为 `***`

## 源码说明

- `HitlSmokeTest`：脚本化冒烟入口（`chat` / `structure` / `persist` / `stream`），逐条打印事件与最终结果；
  `persist` 固定 `sessionId=fixed-session-structure-001`，结构化完成后写入 `DefaultHitlAgentSessionStore`
  （`runtime/persist/agent-sessions/{sessionId}/data.json`），再按同一 `sessionId` 加载并校验状态等价与续跑；
  `stream` 使用 `HttpOpenAiStreamAiModel` 驱动模型流式推理，事件监听将 `echo_assistant_delta` 交给
  `StreamStepPrinter` 实现打字机分步输出，其余事件前先 `finishLine()` 再走 `HitlTestLog.event(event)`，
  避免打字机内容与事件日志粘连。
- `StreamStepPrinter`：流式增量分步打印机，`step` / `currStep` 初始 `start`，分片含 `thinking` 时 `currStep=think`、
  含 `text` 时 `currStep=content`，每次 `currStep != step` 时输出分割行 `============` 换行 `currStep ...`
  （如 `think ...` / `content ...`）并推进 `step`，同时累加 thinking / text 用于断言与一致性校验。
- `TestAgent`：自 `i2f-ai-std` 的 `TestAgent.java.demo` 迁移的交互演示；`createAgent(boolean useStreamModel)`
  可选择流式模型（`true` 时使用 `HttpOpenAiStreamAiModel`），默认 `createAgent()` 为非流式。
- `HitlTestLog`：标准输出双写、按日分片日志文件与事件标准输出统一格式实现。
- `DateVo`：结构化输出示例模型。
- `gui` 包（Swing GUI 验证台）：
  - `HitlGuiApp`：GUI 启动入口（`java -jar ... gui` 或直接运行主类）。
  - `HitlGuiFrame`：主窗口，覆盖新建会话、多轮对话/运行中插话、实时事件流、工具审批面板、
    summary_done 手动恢复、结构化结果展示、会话保存/加载（统一使用 `DefaultHitlAgentSessionStore`）与诊断信息。
  - `SessionConfigPanel`：系统提示词、审批策略（默认 / FullAccess / 全部需审批）、结构化输出与请求载荷回显配置。
  - `ApprovalPanel`：工具调用逐项批准/拒绝与拒绝原因回填。
  - `EventStreamPanel` / `ChatTranscriptPanel` / `GuiRenderUtil`：事件流、对话记录与格式化展示组件。
  - `GuiHitlAgentFactory`：复用 `TestAgent#createAgent()` 完成模型/工具/RAG/技能装配。

## 已执行验证（2026-12-15 流式打字机）

- `stream`（重新 `install` + `package` 后，真实模型 `deepseek-v4.1-flash-1017`）：退出码 0，`runStatus=finish`，
  `deltaCount=40`，`stepHistory=[think, content]`；输出先出现 `============` / `think ...` 与思考内容，再出现
  `============` / `content ...` 与正文内容；最终 `assistant` 文本
  `因为阳光穿过大气时，波长较短的蓝光被空气分子散射得最强烈，更多蓝光进入我们的眼睛，所以天空看起来是蓝色的。`
  与 delta 累加结果一致；日志文件 `runtime/tmp/hitl-test/hitl-test-2026-12-15.log` 新增 `mode=stream` 段，
  UTF-8 中文正常，日志无明文密钥。

## 已执行验证（2026-12-14）

- `chat`：两轮对话通过；工具 `get_current_datetime` 自动执行并回填；事件顺序
  `echo_interject → definition_tool → echo_dynamic_tool → echo_lru_tools → echo_progress → assistant → request_tool → echo_progress → echo_tool → tool → ... → action_run_status(finish)`。
- `structure`：模型调用 `result_store_*` 临时工具，最终 `structureResult` 输出
  `{"data":{"year":2026,"month":12,"day":14,"hour":21,"min":28,"sec":56},"success":true,"message":null}`。
- 边界修复后回归（22:03~22:04，重新 `install` + `package`）：`chat`（22:03:59~22:04:08）退出码 0，两轮均 `finish`；
  `structure`（22:04:11~22:04:22）退出码 0，`structureResult` 输出
  `{"data":{"year":2026,"month":12,"day":14,"hour":22,"min":4,"sec":19},"success":true,"message":null}`；日志无明文密钥。
- 正式化调整后回归（22:49~22:50，重新 `install` + `package`）：`persist` 退出码
  0，固定 `sessionId=fixed-session-structure-001`，
  结构化输出（22:50:02）序列化/加载后 `messageList` 9 条、`historyList` 0 条、`structureResult` 与原始一致，续跑「回复：收到」得到
  `finish`（`messageList` 11 条）并再次保存/加载一致，输出 `persist regression PASS`；
  `chat`（22:50:11~22:50:21）两轮均 `finish`，`structure`（22:50:22~22:50:32）输出
  `{"data":{"year":2026,"month":12,"day":14,"hour":22,"min":50,"sec":30},"success":true,"message":null}`；
  三个模式退出码均为 0，日志明文密钥匹配数为 0。
