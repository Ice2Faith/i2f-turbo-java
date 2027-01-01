# i2f-ai-std `enableDelegateCall` 改造实施方案（修订版 v3）

## 1. 背景与目标

LLM 的 KV Cache 是前缀缓存，请求基本形态为 `system + tools + messages`。当工具数量较多、tools 定义随轮次动态变化时，前缀无法稳定复用。

本方案在 `i2f-ai-std` 源码侧直接实现"固定前缀 + 动态尾缀"的委托调用机制：

- 请求结构固定为：`[固定 tools] + [稳定 system] + [封包后的历史消息] + [仅发送时追加的动态尾消息]`；
- `ToolManager`、`ToolFilter` / `LruToolFilter`、审批 / 限额 / 熔断 / LRU / `ToolCallAround` / 事件总线主路径**保持完全不动
  **；
- 新增控制面开关 `enableDelegateCall`（默认 `true`），关闭时完全走原逻辑，用于对比验证。

### 1.1 核心思想（透明拦截模型）

整个机制只存在于 **Agent 内部两个拦截点**，对模型 API 与用户（事件/历史）均透明：

```
┌──────────── 模型 API 视角：固定 tools + invoke_tool + XML 尾消息 ────────────┐
│                                                                                │
│  rewrite（发送模型前）：封包 + tools 重写 + 尾消息                              │
│      · 历史中"非固定工具"的调用 → 封包为 invoke_tool(toolName, arguments)      │
│      · tools 数组 = 固定工具 + invoke_tool（字典序稳定）                        │
│      · 动态工具 schema + dynamic system → 尾部 XML user 消息（不落历史）        │
│                    ↓ 模型输出 assistant(tool_calls = invoke_tool 封包)          │
│  unwrap（结果写历史前）：解包 → 真实工具调用（id 不变）                         │
│      · 解包失败：原样保留 invoke_tool 调用，丢给后续处理                        │
│                    ↓ 历史 / 事件 / 审批 / 执行 全程只见真实工具（绝对透明）      │
└────────────────────────────────────────────────────────────────────────────────┘
```

- **唯一解包点**：`HitlAgent.inferRound` 中模型结果返回后、写入历史前——**尝试解包**：仅对 `invoke_tool`
  调用尝试解析，其余调用（模型直接输出的具体工具、幻觉工具名）一律原样保留；历史存真实工具形态，`ASSISTANT` / `REQUEST_TOOL` /
  审批 / `ECHO_TOOL` / `TOOL` 事件全部为真实工具，用户视角与改造前完全一致（绝对透明）；
- **模型直接调用具体工具的兼容性**：执行阶段 `HitlToolCallExecutor` 的 `toolManager.support()` 基于 `ToolManager`
  全集判定（与本轮发送给模型的 tools 数组无关），具体工具定义始终存在 → 按现有路径正常执行、限额/LRU/熔断/环绕链原生生效，零影响；
- **唯一封包点**：`rewriteToolsAndAppendTail`（发送模型前）——把历史中的真实工具调用封包回 `invoke_tool`
  形态，模型视角永远只见 `invoke_tool` 协议，历史不会诱导模型直接输出真实工具名；
- **封包键序稳定**：封包 JSON 强制使用**独立实例**的 `Json2Serializer`（`JsonGenerator(ordered=true)`，Map
  键按字典序输出），不复用环境 `jsonSerializer`，保证跨轮、跨会话字节级一致；
- **解包失败兜底**：失败调用原样流入后续流程，最终由 `InvokeToolDelegateHandler` 在 `callTool`
  时校验失败并响应错误文本给模型（复用执行器现有异常→错误 `ToolMessage` 机制，零新增短路逻辑）；
- `HitlToolCallExecutor`、`HitlAgent.applyToolCallApprovalGate`、`HitlPluginInvoker`、`HitlContextInjector`、`LruToolFilter`、`ToolManager`
  **完全不动**。

### 1.2 当前代码基线（本次修订核对结果）

| 事实                                                                         | 状态                                                                                       |
|----------------------------------------------------------------------------|------------------------------------------------------------------------------------------|
| `HitlAgentContext`                                                         | 无 `enableDelegateCall` / `delegateFixedToolNames`，需新增                                    |
| `HitlTurnContext.extensions`（`LinkedHashMap`，懒初始化）                         | **已存在**，dynamic system 聚合可直接使用                                                           |
| `PromptSlot` 枚举（6 个槽位，排序靠 `ordinal()`）                                     | 已存在，改为接口形式（`getSlotType`/`getSlot`）+ 新增 `StdPromptSlot` 枚举与 `PromptSlotType` 顶层枚举（见 6.1） |
| `Json2Serializer` + `JsonGenerator.ordered`（Map 键字典序输出）                    | **已存在**（`i2f-serialize-impl`，`i2f-ai-std` 已依赖），封包字节稳定直接使用                                |
| `ToolCallRequest`（含 transient `rawRequest`，本方案**不使用**）                     | 已存在，不动                                                                                   |
| `HitlPluginCoordinator.applyPromptContributors`                            | 所有 section 统一生成头部 `SystemMessage` 前缀                                                     |
| `HitlPluginCoordinator.collectFixedToolNames`                              | 调用 `HitlContextInjector.isFixedTool` 构建保护名单，`filterTools` 有保护名单保底恢复                      |
| `HitlToolCallExecutor.executeCall`                                         | 异常统一 catch → `call tool error! ...` 文本（解包失败兜底复用此机制）                                      |
| `DelegatingInvokeTools` / `LooseJsonSchemaValidator` / `ValidateException` | **已在框架** `i2f.ai.std.tool.delegating` 包，存在缺陷需拆分与修复（见第 8 章）                               |
| `HitlRuntimeContext.jsonSerializer()`                                      | 已存在，尾消息序列化使用（封包固定用 ordered `Json2Serializer`，见 7.3）                                      |
| `XmlUtil.escapeXmlComponent`（`i2f-xml` 模块，转义 `& < > ' "` 五字符）              | 已存在；`i2f-xml` 已通过 `i2f-serialize-impl` 传递引入 `i2f-ai-std`，直接使用、无需新增依赖                     |

---

## 2. 设计原则

针对"高扩展性、少修改、可读性高、代码质量高、副作用低、保留控制面开关"的约束：

1. **单一收口**：全部委托调用逻辑（固定工具判定 / 解包 / 封包 / 尾消息构建）收口到新增静态工具类 `HitlDelegateCallSupport`
   （无状态），引擎侧只保留 2 个薄调用点（`HitlAgent.inferRound` 中解包与 rewrite 各一处）；XML
   转义复用 `XmlUtil.escapeXmlComponent`；
2. **少修改
   **：`HitlToolCallExecutor`、`HitlAgent.applyToolCallApprovalGate`、`HitlContextInjector`、`LruToolFilter`、`HitlPluginInvoker`、`HitlHistoryCompactor`
   **完全不动**；实际改动共 16 个文件：新增 4
   个（`HitlDelegateCallSupport`、`PromptSlotType`、`StdPromptSlot`、`InvokeToolDelegateHandler`）+ 修改 6
   个（`HitlAgent`、`HitlAgentContext`、`HitlPluginCoordinator`、`PromptSlot`
   （枚举→接口）、`DelegatingInvokeTools`、`LooseJsonSchemaValidator`）+ 槽位常量引用迁移 6 个（`PromptSection` 与 5 个
   Contributor/Adapter，仅 `PromptSlot.XXX` → `StdPromptSlot.XXX` 常量替换）（见第 9 章）；
3. **绝对透明**：历史与全部事件为真实工具形态，用户无感知；模型 API 只见 `invoke_tool` 协议；
4. **低副作用**：
    - 开关 `false` 时所有分支跳过，行为与改造前逐字节一致；
    - 开关 `true` 但 `ToolManager` 未注册 `invoke_tool` 时**自动退化**（跳过封包/重写，保持原行为），因此默认 `true`
      对未接入的使用方零影响；
    - 解包/封包只作用于刚返回的模型结果与 `modelReq` 发送视图（封包基于 copy
      副本替换列表项），从不修改 `session.messageList` 历史对象；
    - 尾消息只进 `modelReq.messageList`，不落 `session.messageList`、不进压缩/归档；
5. **可读性**：常量集中（工具名、XML 标签、扩展键）、方法单一职责（判定 / 解包 / 封包 / 构建分离）、注释沿用工程现有风格；
6. **控制面开关保留**：`enableDelegateCall`（默认 `true`）+ `delegateFixedToolNames`（额外固定工具名），均属会话创建时注入的配置项。

---

## 3. 控制面开关

修改 `i2f.ai.std.agent.HitlAgentContext`（Lombok `@Data`）：

```java
// ///////////////////////////////////////////
// 委托调用改造：固定 tools + 动态尾部消息
// 是否启用委托工具调用改造（固定 tools + 动态尾部消息）
// 默认开启；设为 false 用于与旧行为做对比验证
// 注意：即使开启，若 ToolManager 未注册 invoke_tool 工具，运行时自动退化为原行为
protected boolean enableDelegateCall = true;

// 额外固定工具名（除框架保护工具、invoke_tool、结构化结果工具之外）
// 配置的工具必须真实存在于 ToolManager，否则无效果
// 注意：仅在 enableDelegateCall=true 时生效，开关关闭时该配置完全无效
protected List<String> delegateFixedToolNames = new ArrayList<>();
```

- 开关控制范围（3 个分支点，全部以 `ctx.isEnableDelegateCall()` 为前置条件）：
    1. `inferRound` 模型结果写历史前：`unwrapAssistant`（解包）；
    2. `inferRound` 发送模型前：`rewriteToolsAndAppendTail`（封包 + tools 重写 + 尾消息）；
    3. `applyPromptContributors`：按槽位类型（stable/dynamic）决定头部插入或尾部聚合。
- 开关为 `false` 时：以上分支均不执行，与改造前行为一致（注：`applyPromptContributors` 的排序 Comparator
  两级比较迁移为共享代码、不受开关控制，但对现有 6 个标准槽位排序结果与改造前 `ordinal()` 完全等价，见 6.2）；
- 退化安全：开关为 `true` 但本轮 `modelReq.toolList` 中不存在 `invoke_tool`
  定义（未注册或被裁）时，`rewriteToolsAndAppendTail` 整体跳过（不封包、不重写、不追加尾消息），解包分支因无 `invoke_tool`
  调用天然无效果。

---

## 4. 固定工具定义

固定工具集合判定统一收口到 `HitlDelegateCallSupport.isFixedTool(ToolDefinition tool, HitlAgentContext ctx)`
，满足任一条件即为固定工具：

1. 原有框架保护工具：`HitlContextInjector.isFixedTool(tool, ctx)`（`search_tools`、`load_tools_by_names`、技能/RAG/回收工具等）；
2. 工具名为 `invoke_tool`（且 `ctx.isEnableDelegateCall()` 为 true）；
3. `ctx.getDelegateFixedToolNames()` 中配置的工具名（**仅在 `enableDelegateCall=true` 时生效**，开关关闭时该配置完全无效，与原行为一致）。

会话结构化结果临时工具 `session.getStructureResultTool()` **不纳入 `isFixedTool`**（其签名为 `(tool, ctx)`，无 session
参数）：该工具由 `inferRound` 在 `applyToolStage` 之后单独追加、不经 `ToolFilter`
裁剪，无需保护；在 `rewriteToolsAndAppendTail` 的 tools 重写步骤中单独纳入固定集（此处可访问 session），与其余固定工具一并参与字典序排序。

要点：

- `HitlDelegateCallSupport.isFixedTool` 内部先调用 `HitlContextInjector.isFixedTool` 做基础判定，再叠加第 2/3 条——依赖方向单向，
  **无循环依赖**；
- **不改动 `HitlContextInjector.isFixedTool`**，只将 `HitlPluginCoordinator.collectFixedToolNames`
  中的调用点替换为 `HitlDelegateCallSupport.isFixedTool`；
- **不改动 `LruToolFilter`**：即使 `invoke_tool` 被 LRU 裁剪，引擎 `filterTools` 的保护名单保底恢复（恢复在尾部，rewrite
  阶段统一按字典序重排，最终顺序不受影响）；`invoke_tool` 因解包后按真实工具名记录 LRU，本身不会进入 `lruToolNames`；
- 固定 tools 必须按**名称字典序**稳定排序并去重（执行点：`rewriteToolsAndAppendTail` 的 tools 重写步骤，见
  7.2），保证跨轮、跨会话字节级一致；
- 固定 tools 与 system 中不能出现 sessionId、UUID、时间、用户名等会话级变量（结构化结果工具的 uuid 例外见第 11 章降级说明）；
- 若 `enableDelegateCall=true` 但 `invoke_tool` 无法从 `ToolManager` 获取定义，则本次跳过重写，保持原行为，避免暴露无法调用的动态工具。

---

## 5. 动态尾部消息格式

动态内容由 `HitlDelegateCallSupport.rewriteToolsAndAppendTail` 生成，**作为一条独立的 `UserMessage`
追加到 `modelReq.getMessageList()` 最末尾**（不合并、不改写最后一条真实 user
消息），只在本次请求生效，不写入 `session.messageList`。

XML 结构约定（固定标签名作为稳定协议，根节点 `<runtime-context>`）：

```xml
<runtime-context>
To call a tool listed in tool-definitions, call the fixed tool `invoke_tool`
with parameter toolName (tool name) and arguments (JSON object of that tool's parameters).
<tool-definitions>
  <tool name="..." description="...">
    <parameters>{"type":"object","properties":{...},"required":[...]}</parameters>
  </tool>
</tool-definitions>
<system-reminders>
  <system>...dynamic system prompt section 1...</system>
  <system>...dynamic system prompt section 2...</system>
</system-reminders>
</runtime-context>
```

规则：

- 动态工具来自 `modelReq.getToolList()` 中剔除固定工具后的剩余工具（原始 `ToolFilter` / `LruToolFilter`
  的过滤结果不变，只影响哪些动态工具进入尾消息）；
- 动态工具按工具名排序，去重；每个动态工具生成一个 `<tool>`（`name` / `description` 属性 + `<parameters>`
  子元素），`parameters` 取 `ToolDefinition.getJsonSchema().getParameters()` 后经 `runtime.jsonSerializer()` 序列化（schema
  本身稳定，不要求 ordered）；
- 每个 dynamic system section 生成一个 `<system>` 子元素（内容为 section content）；
- 所有文本使用 **`XmlUtil.escapeXmlComponent`** 转义（`&` `<` `>` `'` `"` 五字符，属性值与文本内容通用），统一转义、不用
  CDATA（避免 `]]>` 破坏结构）；`XmlUtil` 位于 `i2f-xml` 模块（已通过 `i2f-serialize-impl` 传递引入），直接使用；
- **动态工具与 dynamic system 均为空时只跳过尾消息追加，封包与 tools 重写仍然执行**（空动态集时固定前缀收益仍在）；
- 尾消息不落历史、不进压缩/归档；开启 `enableEchoRequestPayload` 时调试载荷可见封包视图与尾消息（即模型真实所见），属正常现象；
- 同一轮 `inferRound` 内只调用一次，模型重试/环绕链不会重复追加。

---

## 6. System 固定处理（槽位类型机制）

新增槽位类型维度，将"稳定内容"与"动态内容"的装配策略声明化。**`PromptSlot` 改为类似 JDBC `SQLType` 的接口形式
**（`getSlotType` / `getSlot`），框架内置 6 个槽位由 `StdPromptSlot` 枚举实现该接口（类似 `JDBCType implements SQLType`
），第三方可自定义槽位实现接口接入：

### 6.1 `PromptSlot` 接口化（JDBCType 形式）

```java
/** 提示词槽位（类似 JDBC SQLType 接口）：声明稳定性类型与槽位标识，支持第三方自定义槽位 */
public interface PromptSlot {
    /** 槽位稳定性类型（STABLE 头部插入 / DYNAMIC 尾部聚合） */
    PromptSlotType getSlotType();
    /** 槽位标识（标准槽位为枚举名） */
    String getSlot();
}

/** 槽位稳定性类型 */
public enum PromptSlotType {
    /** 稳定内容：随会话不变，装配为头部 SystemMessage（命中 KV Cache 前缀） */
    STABLE,
    /** 动态内容：可能随轮次变化，聚合到尾部消息（发送时追加，不落历史） */
    DYNAMIC
}

/** 标准提示词槽位（类似 JDBCType 实现 SQLType）：承载框架内置 6 个槽位 */
public enum StdPromptSlot implements PromptSlot {
    STABLE_SYSTEM(PromptSlotType.STABLE),   // 稳定系统提示词（最靠近列表头）
    TOOL_DYNAMIC(PromptSlotType.STABLE),    // 动态工具加载提示（静态文本）
    SKILL_LIST(PromptSlotType.DYNAMIC),     // 技能清单
    SKILL_RECOMMEND(PromptSlotType.DYNAMIC),// 技能推荐
    RAG_POSITIVE(PromptSlotType.DYNAMIC),   // 主动 RAG 结果
    DYNAMIC_TURN(PromptSlotType.DYNAMIC);   // 外部/每轮动态提示词

    private final PromptSlotType slotType;

    StdPromptSlot(PromptSlotType slotType) {
        this.slotType = slotType;
    }

    @Override
    public PromptSlotType getSlotType() {
        return slotType;
    }

    @Override
    public String getSlot() {
        return name();
    }

    /** 标准槽位序号（非标准槽位返回 -1），供装配排序使用 */
    public static int ordinalOf(PromptSlot slot) {
        return slot instanceof StdPromptSlot ? ((StdPromptSlot) slot).ordinal() : -1;
    }
}
```

- 文件拆分：`PromptSlot.java`（枚举 → 接口）、新增 `PromptSlotType.java`（顶层枚举）、新增 `StdPromptSlot.java`；
- 扩展性：新增槽位时第三方自定义实现 `PromptSlot` 接口即可（新枚举/常量类），`PromptSection.of(slot, ...)`
  直接接收接口类型，分流与排序逻辑零改动；
- 排序语义迁移：现有 `(slot.ordinal(), order)` 一级比较改为两级比较——先比 `getSlotType()` 声明顺序（STABLE 前、DYNAMIC
  后），同类型内标准槽位按 `StdPromptSlot.ordinalOf` 序号（即枚举声明顺序），自定义槽位（非 `StdPromptSlot`
  ）排在标准槽位之后、按 `getSlot()` 字典序（自定义实现应保证 `getSlot()` 非空，比较实现做 null 兜底）；现有 6
  个槽位的相对顺序与改造前完全一致（`STABLE_SYSTEM` < `TOOL_DYNAMIC` < `SKILL_LIST` < `SKILL_RECOMMEND` < `RAG_POSITIVE` < `DYNAMIC_TURN`）；
- `PromptSection.slot` 字段类型仍为 `PromptSlot`（接口，对外 API 不破坏），默认值迁移为 `StdPromptSlot.DYNAMIC_TURN`；
- 常量引用迁移：现有 9 处 `PromptSlot.XXX` 引用（`HitlPluginCoordinator` 2 处、`PromptSection` 2 处、4 个 Contributor、1 个
  Adapter）改为 `StdPromptSlot.XXX`（仅常量替换）；
- `TOOL_DYNAMIC` 为静态文本（`DynamicToolLoaderTools.SYSTEM_PROMPT`），保留在稳定 system 中节省尾消息
  token（若其文案变更会改变缓存前缀，需注意）。

### 6.2 `applyPromptContributors` 按类型分流

修改 `HitlPluginCoordinator.applyPromptContributors` 的**装配循环**（受开关控制，其余逻辑不动）：

```java
boolean delegated = ctx != null && ctx.isEnableDelegateCall();
for (PromptSection section : sections) {
    if (delegated && HitlDelegateCallSupport.isDynamicSlot(section.getSlot())) {
        // dynamic 槽位：content 收集到 turn extensions（键 EXT_KEY_DYNAMIC_SYSTEM_SECTIONS），
        // 由 rewrite 阶段合并进尾消息 <system-reminders>；回显事件仍按原逻辑发射，保持 UI 行为不变
        HitlDelegateCallSupport.collectDynamicSystemSection(turn, section);
        emitPromptEcho(session, section);
        continue;
    }
    // 原逻辑：生成头部 SystemMessage
    ...
}
```

- `isDynamicSlot` 对 `slot == null` 或 `getSlotType() == null` 兜底按 `DYNAMIC_TURN` / DYNAMIC 处理（与现有排序兜底一致）；
- 回显事件 payload 用 section content 构造 `SystemMessage` 转 `HitlMessage`（仅用于 UI 回显，不进消息列表）；
- 排序 Comparator 同步迁移为两级比较（见 6.1 排序语义：类型优先 + 标准槽位声明序 + 自定义槽位字典序兜底），现有 6 槽位相对顺序不变；
- `enableDelegateCall=false` 时逻辑完全不变（全部槽位头部插入、排序两级比较与改造前 `ordinal()` 顺序等价）。

---

## 7. 解包与封包（透明拦截实现）

### 7.1 解包：模型结果写历史前（唯一解包点）

`HitlDelegateCallSupport.unwrapAssistant(HitlAgentSession session, HitlTurnContext turn, AssistantMessage resp)`：

- 在 `HitlAgent.inferRound` 中 `invokeModelWithPlugins` 返回后、写入历史/发射事件前调用（受开关控制）；
- **尝试解包语义**：仅对名称为 `invoke_tool` 的调用尝试解析，**其余调用一律原样保留**（不拦截、不改写）：
    - 名称不是 `invoke_tool` 的调用（模型直接输出的具体工具调用——包括固定工具、动态工具、幻觉工具名）原样保留；
    - 模型因历史原因直接调用具体工具时不受任何影响：执行阶段 `HitlToolCallExecutor` 的 `toolManager.support()`
      基于 `ToolManager` 全集判定（与本轮发送给模型的 tools 数组无关），工具定义存在即按现有路径正常执行；
- 遍历 `resp.getToolCallRequestList()`，构造**新列表**并设置回 `resp`（resp
  刚返回、尚无外部引用，零副作用）；对名称为 `invoke_tool` 的调用：
    1. 解析 `arguments`（支持 Map/JSON 对象、JSON 字符串），提取 `toolName` 与嵌套参数；
    2. 拒绝 `toolName` 为空、等于 `invoke_tool`（防自递归）、在 `ToolManager` 中找不到定义；
    3. 使用修复后的 `LooseJsonSchemaValidator` 对真实工具的 `getJsonSchema().getParameters()` 校验嵌套参数；
    4. 解析或校验失败：**原样保留 invoke_tool 调用**（不抛异常），丢给后续流程——审批照常按 invoke_tool 定义走 ApprovalPolicy
       链（默认策略下 AUTO tag 放行；自定义策略可能暂停审批，行为可预测、无特判），执行时由 `InvokeToolDelegateHandler`
       校验失败、响应错误文本（见第 8 章）；
    5. 校验通过：构造真实 `ToolCallRequest`（`id` 沿用、`name`=toolName、`arguments`=嵌套参数经 **ordered `Json2Serializer`
       规范化**的 JSON 字符串）；
- 随后按原流程写入 `session.messageList` 与 `usedReq`；
- **绝对透明**：`ASSISTANT` / `REQUEST_TOOL` / 审批 / `ECHO_TOOL` / `TOOL` 事件与历史全部为真实工具形态，用户无感知；
- 历史存真实工具形态后，审批门与执行器**无需任何改动**（原有逻辑直接生效：真实工具的 tags/策略/限额/LRU/熔断/环绕链）。

### 7.2 封包：发送模型前（唯一封包点）

在 `rewriteToolsAndAppendTail`（`invokeModelWithPlugins` 之前）中，**只作用于 `modelReq` 发送视图，历史对象不动**：

- **共享引用约束（关键）**：`HitlMessage.toAiMessage()` 直接返回内部持有的 `AiMessage` 引用（不拷贝），`modelReq`
  中的消息与 `session.messageList` 历史是**同一对象**——封包严禁就地修改，必须基于 `copy()` 副本操作并替换 `modelReq`
  列表项（`AssistantMessage.copy()` 已深拷贝 toolCalls，可安全修改）；
- 遍历 `modelReq.getMessageList()`，仅处理 `AssistantMessage`：其 tool_calls 中满足封包条件的调用 →
  在副本上生成封包 `ToolCallRequest`（`id` 沿用、`name`=invoke_tool、`arguments`=封包 JSON），替换为新消息；
- **不封包 `ToolMessage`**：模型协议（OpenAI 等）发送 tool 消息只取 `id + text`，`request` 字段不发送给模型；echo 调试载荷中
  tool 消息保持真实工具形态，与"绝对透明"口径一致；
- **封包条件**（满足全部才封包）：
    1. 调用名为非固定工具（不在本轮固定工具名集合）；
    2. `ToolManager` 中存在该工具定义；

    -
    固定工具直接调用原样保留；幻觉工具名原样保留（执行时自然报错）；模型直接输出的真实动态工具名也会被封包为 `invoke_tool` →
    下轮解包正常执行（协议闭环）；
- 历史不变：`HitlMessage` 历史始终为真实工具，封包视图仅存在于 `modelReq`；

**tools 重写（固定集 + 排序交付）**：

- `rewriteToolsAndAppendTail` 将 `modelReq.toolList` **整体替换**为固定工具集合（框架保护工具 + `invoke_tool` +
  结构化结果工具 + `delegateFixedToolNames`）；其中结构化结果工具在此处单独纳入（`inferRound` 单独追加、不经 `ToolFilter`
  裁剪，无需在 `isFixedTool` 中保护）；
- **强制按 name 字典序排序、去重后交付给模型 API**——开启开关后给模型的 tools 始终固定且顺序稳定，是缓存前缀字节级一致的前提；
- 排序仅作用于重写路径（`enableDelegateCall=true`）；开关关闭时保持 `applyToolStage` 原始产出顺序，不排序（原行为不变）；
- 动态工具 = `modelReq.toolList`（`applyToolStage` 产出）中剔除固定工具后的剩余工具，按名排序后进入尾部 XML 尾消息（见第 5
  章）。

### 7.3 封包 JSON 字节稳定性（强制约定）

- 封包 `arguments` 结构固定为 `{"arguments": <嵌套参数对象>, "toolName": "<真实工具名>"}`；
- **强制使用独立实例的 `Json2Serializer`**（在 `HitlDelegateCallSupport` 内定义专用常量：`JsonGenerator`
  克隆后置 `ordered=true`），封包序列化专用，**不复用环境中的 `jsonSerializer`**：Map 键按字典序输出，保证：
    - 外层键序固定（`arguments` < `toolName`，字典序）；
    - 嵌套参数键序固定（与模型输出键序无关）；
    - 解包时嵌套参数已用同一 ordered serializer 规范化存入历史，历史不变 → 封包字节不变 → 跨轮、跨会话缓存前缀稳定；
- 不得使用 `runtime.jsonSerializer()`（其实现可替换、配置多变，键序不可控）；ordered `Json2Serializer` 作为**独立常量实例**
  内置在 `HitlDelegateCallSupport`（与任何环境 serializer 无关），解包规范化与封包序列化统一使用同一实例；
- 验证方式：同一参数对象重复封包，两次输出字节完全一致（单元测试固化）。

---

## 8. `DelegatingInvokeTools` 拆分与兜底拦截

`DelegatingInvokeTools`、`LooseJsonSchemaValidator`、`ValidateException` 已在框架 `i2f.ai.std.tool.delegating` 包，*
*无需迁移，仅做拆分、修复与补强**。当前 `DelegatingInvokeTools.java` **仅作为主要逻辑的参考，非最终形式**。

### 8.1 工具定义壳与执行逻辑拆分

**（1）`DelegatingInvokeTools`（工具定义壳，schema 唯一来源）**

- 只承担 `invoke_tool` 固定 JsonSchema
  的定义职责：`@Tools`、`@Tool(value = "invoke_tool", tags = {AUTO_VALUE, READONLY_VALUE})`
  ，方法签名固定为 `Object invoke_tool(String toolName, Object arguments)`；
- 方法体一行委托给处理类（`new InvokeToolDelegateHandler(...).invoke(toolName, arguments)`），**不内嵌任何业务逻辑**；
- 收益：schema 字节只由注解与方法签名决定，执行逻辑迭代不影响 `invoke_tool` 的 tools 定义稳定性（KV Cache
  前提）；工具注册、注解扫描等既有机制无需感知拆分。

**（2）`InvokeToolDelegateHandler`（新增处理类，执行逻辑与失败拦截收口）**

- 位置：`i2f.ai.std.tool.delegating` 包；构造器/setter 注入 `toolManager` 与 `IJsonSerializer`；
- `invoke(String toolName, Object arguments)` 承载"验证 + 委托 `toolManager.callTool`"逻辑，并修复参考实现中的缺陷：
    - **注入**：增加构造器与 setter 注入 `toolManager`（参考实现无注入途径）；
    - **异常处理修复**：参考实现 `catch (Throwable e) { if (e instanceof ValidateException) throw e; }`
      逻辑反了——非 `ValidateException` 异常被静默吞掉；改为校验异常与其他异常一律向上抛出（fail-safe，不吞错）；
    - **防自递归修复**：参考实现 `toolName == "invoke_tool"` 时会在 `callTool` 后无限递归；显式拒绝 `toolName`
      为空或等于 `invoke_tool`；
    - **失败即抛**：找不到工具定义、参数校验失败统一抛 `ValidateException` / `IllegalArgumentException`，不静默放行；
    - `arguments` 兼容 Map/Object/JSON 字符串三种形态；
- 提供静态复用方法 `parseAndValidate(toolManager, serializer, toolName, arguments)`
  （返回规范化后的真实调用参数，失败抛 `ValidateException`），**解包逻辑（7.1）复用同一方法**，验证规则单一来源；
- 失败拦截语义（对应"解包失败原样丢给后面"）：解包失败残留的 `invoke_tool` 调用流经审批（照常按 invoke_tool 定义走
  ApprovalPolicy 链，默认策略 AUTO 放行）后到达 `executeCall` → `toolManager.callTool(invoke_tool)` →
  本处理类 `parseAndValidate` 失败抛异常 → 执行器现有 catch 机制生成 `call tool error! ...` 错误 `ToolMessage` 反馈模型——
  **无需在 `HitlToolCallExecutor` 新增任何短路代码**；
- 兜底语义：处理类不注入 `HitlAgentContext` 开关状态——开关开启时正常链路不可达（解包已拦截），开关关闭时为对比基线（普通工具路径），属
  fail-safe，避免工具侧与 Agent 控制面的耦合。

### 8.2 `LooseJsonSchemaValidator` 修复

- **OBJECT 分支入口类型校验**：当前 obj 非 null 且为 String/Number/数组等非对象类型时，`required` / `properties`
  校验通过 `Visitor.visit` 静默通过或抛非预期异常；改为入口先判定 obj 必须为 `Map` 或
  POJO（拒绝基础类型、日期、数组、`Iterable`），否则抛 `ValidateException`；
- **required 校验**：`Map` 用 `containsKey` 判定、POJO 用字段存在性判定，避免 `Visitor.visit` 行为差异导致的漏检；
- **错误信息**：携带期望类型与实际类型、完整路径（如 `at \`a.b[0].c\``）；
- 保留与 `RichConverter` 宽松转换兼容的语义（Number/Integer、enum 大小写不敏感等）。

---

## 9. 源码改造清单

### 9.1 新增：`i2f.ai.std.agent.internal.HitlDelegateCallSupport`

- 常量：`INVOKE_TOOL = "invoke_tool"`、`EXT_KEY_DYNAMIC_SYSTEM_SECTIONS`、尾消息 XML
  标签（`runtime-context` / `tool-definitions` / `system-reminders` 及子标签 `tool` / `system`）、**独立
  ordered `Json2Serializer` 常量实例**（`JsonGenerator` 克隆 + `ordered=true`，与环境的 `runtime.jsonSerializer()` 完全隔离）；
- `isFixedTool(ToolDefinition tool, HitlAgentContext ctx)`（三条：框架保护 + `invoke_tool` +
  开关开启时的配置名；内部先调 `HitlContextInjector.isFixedTool`，单向依赖）；
- `isDynamicSlot(PromptSlot slot)`、`collectDynamicSystemSection(HitlTurnContext turn, PromptSection section)`；
- `unwrapAssistant(HitlAgentSession session, HitlTurnContext turn, AssistantMessage resp)`
  （复用 `InvokeToolDelegateHandler.parseAndValidate`）；
- `rewriteToolsAndAppendTail(HitlAgentSession session, HitlTurnContext turn, AiRequest modelReq)`（封包 assistant
  tool_calls（copy 后替换）+ tools 固定集重写并排序（含 structureResultTool）+ 尾消息；`invoke_tool` 缺失时整体跳过）；
- XML 构造工具方法（私有静态）；转义复用 `XmlUtil.escapeXmlComponent`（`i2f-xml` 模块）。

### 9.2 修改：`i2f.ai.std.agent.HitlAgentContext`

- 新增 `enableDelegateCall = true`；
- 新增 `delegateFixedToolNames = new ArrayList<>()`。

### 9.3 槽位接口化拆分：`PromptSlot` / `PromptSlotType` / `StdPromptSlot`

- `PromptSlot` 枚举改为接口（`getSlotType()` / `getSlot()`）；新增顶层枚举 `PromptSlotType` 与 `StdPromptSlot` 枚举（6
  槽位实现接口，含 `ordinalOf` 静态方法，见 6.1）；
- `PromptSection` 及 9 处 `PromptSlot.XXX` 常量引用迁移为 `StdPromptSlot.XXX`（`PromptSection.slot`
  字段类型仍为 `PromptSlot` 接口，对外 API 不破坏，仅常量引用替换）。

### 9.4 修改：`i2f.ai.std.agent.internal.HitlPluginCoordinator`

- `collectFixedToolNames`：`HitlContextInjector.isFixedTool(tool, ctx)`
  替换为 `HitlDelegateCallSupport.isFixedTool(tool, ctx)`（**一处调用点替换**）；
- `applyPromptContributors`：装配循环内按 6.2 做槽位类型分流（受开关控制，回显事件不变）；排序 Comparator 同步迁移为两级比较（见
  6.1）。

### 9.5 修改：`i2f.ai.std.agent.HitlAgent`（仅 2 处调用点）

- `inferRound` 中模型结果返回后、写历史前：

```java
AssistantMessage resp = invokeModelWithPlugins(session, turn, modelReq);
// [enableDelegateCall] 解包：invoke_tool → 真实工具（绝对透明；失败原样保留）
if (ctx.isEnableDelegateCall()) {
    resp = HitlDelegateCallSupport.unwrapAssistant(session, turn, resp);
}
```

- `inferRound` 中 `structureResultTool` 追加与 LRU 回显之后、`invokeModelWithPlugins` 之前：

```java
// [enableDelegateCall] 封包 + tools 重写 + 动态尾消息（发送模型前唯一拦截点）
if (ctx.isEnableDelegateCall()) {
    HitlDelegateCallSupport.rewriteToolsAndAppendTail(session, turn, modelReq);
}
```

- `applyToolCallApprovalGate`、`drive`、`runGenerateLoop` 等其余逻辑**不动**。

### 9.6 改造：`i2f.ai.std.tool.delegating.DelegatingInvokeTools`（定义壳化）

- 按 8.1 改造为纯 schema 定义壳：保留 `@Tools` / `@Tool` 注解与方法签名，方法体一行委托处理类，移除内嵌逻辑（当前文件仅作逻辑参考）。

### 9.7 新增：`i2f.ai.std.tool.delegating.InvokeToolDelegateHandler`

- 按 8.1 承载解析/校验/委托执行与失败拦截，提供静态 `parseAndValidate` 复用方法，可独立单测。

### 9.8 修复：`i2f.ai.std.tool.delegating.LooseJsonSchemaValidator`

- 按 8.2 修复（OBJECT 入口类型校验、required 判定、错误信息）。

### 9.9 注册说明（应用侧）

- 应用在创建 `ToolManager` 时注册 `DelegatingInvokeTools` 实例（与 `DynamicToolLoaderTools`
  注册位置一致），并向其注入持有 `toolManager` 的 `InvokeToolDelegateHandler`；
- 未注册时 `enableDelegateCall=true` 自动退化（见第 3 章），无任何副作用；
- 建议为 `InvokeToolDelegateHandler` / `LooseJsonSchemaValidator` 补充框架侧单元测试（见第 12 章）。

---

## 10. 请求与执行时序（开关开启，对齐当前 `inferRound` 实现）

```
inferRound（HitlAgent，当前代码顺序）:
  1. 轮首 drainPendingMessages（插话安全边界）
  2. 会话历史 → modelReq 消息列表（历史为真实工具形态；HISTORY_READY 阶段钩子）
  3. applyPromptContributors：
       [stable 槽位] → 头部 SystemMessage（STABLE_SYSTEM / TOOL_DYNAMIC）
       [dynamic 槽位] → turn extensions 聚合（SKILL_LIST / SKILL_RECOMMEND / RAG_POSITIVE / DYNAMIC_TURN）
       （受开关控制；回显事件全部照常发射）
  4. applyToolStage：ToolManager.listTools + ToolFilter/LRU（逻辑不变，产出候选工具集）
  5. HitlToolCallExecutor.execute（原逻辑零改动）：
       历史上末条 assistant 为真实工具调用 → 真实工具原生执行 + 限额/LRU/熔断/环绕链
       仅解包失败残留的 invoke_tool → handler 校验失败 → 错误 ToolMessage（现有 catch 机制）
  6. recycleToolMessage / drainPendingMessages / mergeTopSystemMessage（全部先于 rewrite，互不干扰）
  7. session.setToolList 快照（保持原语义：过滤后的源工具全集）
  8. 追加 structureResultTool、发射 ECHO_LRU_TOOLS（不变）
  9. [enableDelegateCall] rewriteToolsAndAppendTail：
       a. 封包：modelReq 中非固定工具的 assistant tool_calls → invoke_tool
          （基于 copy() 副本替换，严禁就地修改共享历史对象；id 沿用；JSON 用 ordered Json2Serializer，键序字节稳定）
          ToolMessage 不封包（协议只发 id+text）
       b. tools 重写：固定工具 + invoke_tool + structureResultTool（字典序稳定重排）
       c. 尾消息：动态工具 schema + dynamic system sections → XML UserMessage 追加
          （invoke_tool 缺失时整体跳过，保持原行为）
  10. invokeModelWithPlugins → 模型返回 assistant(tool_calls = invoke_tool 封包)
      [enableDelegateCall] unwrapAssistant：invoke_tool → 真实工具（id 不变；失败原样保留）
  11. 写入 session 历史 + usedReq，发射 ASSISTANT / REQUEST_TOOL（真实工具形态，绝对透明）

runGenerateLoop 工具审批门（HitlAgent.applyToolCallApprovalGate，零改动）:
  历史为真实工具 → 按真实工具 tags / ApprovalPolicy / 默认策略原生判定
  （需要审批则暂停；否则进入下一轮 inferRound 执行）
```

---

## 11. 历史与 KV Cache 说明

- 请求序列：第 N 轮 `[固定 tools, 稳定 system, H(封包), U_dyn(N)]`；第 N+1
  轮 `[固定 tools, 稳定 system, H(封包), A_N(封包), T_N(封包), U_dyn(N+1)]`；
- `U_dyn(N)` 不落历史，因此最长公共前缀止于 `H`：稳定的 `tools + system + 封包历史主体` 命中缓存；上一轮 `A_N`/`T_N`
  及本轮动态尾块需重新 prefill（滑动一轮重算，下一轮进入稳定历史后命中）；
- **封包字节稳定性是缓存命中的前提**：封包 JSON 强制 ordered `Json2Serializer`（键字典序）+ 解包时嵌套参数规范化 + `id`
  沿用——历史不变则发送字节不变；
- 换来的是历史不膨胀、不累积重复 Schema；动态尾块每轮都发送，工具极多时应控制尾块仅含 LRU/推荐后的动态工具子集；
- 跨会话共享 `tools + system` 是最大收益，务必保证其中无会话级变量；
- **结构化输出降级说明**：`structureResultTool` 名称为 `前缀_uuid`，属会话级变量，启用结构化输出时 tools
  前缀跨会话不共享（会话内跨轮仍稳定）；如需跨会话收益，后续可将结构化结果工具同样改走尾消息（本期不做）；
- 历史压缩/截断改变 `H` 时缓存失效属于正常现象；
- `enableMergeTopSystemMessage=true` 时合并置顶在 rewrite 之前执行，尾消息追加无冲突。

---

## 12. 验证与对比测试计划

单元测试：

- `isFixedTool`：框架保护工具、`invoke_tool`、配置固定工具（仅开关开启时生效）均固定；structureResultTool 不参与 `isFixedTool`
  、在 rewrite 重写时纳入固定集并参与排序；排序稳定；
- `unwrapAssistant`：合法解包（id 不变、name=真实工具、arguments 为 ordered 规范化 JSON）；未知工具/自递归/非法 JSON/schema
  校验失败原样保留 `invoke_tool` 调用；**非 `invoke_tool` 调用（模型直接输出的具体工具，含固定/动态/幻觉工具名）一律原样保留、不解包
  **；
- `rewriteToolsAndAppendTail`：
    - 封包：非固定工具调用封包为 invoke_tool（id 不变）；固定工具原样；幻觉工具名原样；ToolMessage
      不封包；`session.messageList` 不变（copy 后替换，共享引用不被修改）；
    - 字节稳定性：同一参数对象重复封包两次输出字节完全一致（ordered serializer 固化测试）；
    - tools 重写：只含固定工具 + invoke_tool，字典序稳定；动态工具正确移入 XML 尾消息；`parameters` JSON 与 XML
      转义正确（`XmlUtil.escapeXmlComponent`
      五字符全转义、属性值与文本内容均覆盖）；根节点 `runtime-context`、`tool-definitions`/`tool`、`system-reminders`/`system`
      嵌套正确；无动态内容不追加尾消息但封包/重写照常；`invoke_tool` 缺失时整体跳过；
- `PromptSlot` 接口与 `StdPromptSlot`：6 槽位 `getSlotType` / `getSlot`
  正确；排序两级比较（类型优先、标准槽位声明序、自定义槽位排标准后按 `getSlot` 字典序）；`isDynamicSlot(null)` 兜底
  DYNAMIC；自定义实现类接入分流正确；
- `InvokeToolDelegateHandler`：自递归拒绝、找不到工具抛错、校验失败抛 `ValidateException`（不被吞）、`arguments`
  三种形态（Map/Object/JSON 字符串）兼容；
- `LooseJsonSchemaValidator`：OBJECT 非对象输入（String/Number/数组）必须拒绝；required（Map 与 POJO）、嵌套路径错误信息清晰；
- `DelegatingInvokeTools` 定义壳：方法签名与注解不变时 JsonSchema 字节稳定。

集成对比（同一会话脚本，分别设置 `enableDelegateCall=true/false`）：

- `true`：
    - 请求 `tools` 只含固定工具 + `invoke_tool`，顺序稳定（字典序）；
    - 尾部 user 消息含动态工具 Schema + dynamic system，且不在 `session.messageList`；
    - 模型 `invoke_tool` 调用解包后：历史/`ASSISTANT`/`REQUEST_TOOL`/审批/`ECHO_TOOL`/`TOOL` 事件全部为真实工具（绝对透明验证）；
    - 审批按真实工具策略/ tags 判定；拒绝时按 `callId` 返回拒绝结果；批准后真实工具执行成功、结果配对；
    - 限额/熔断/LRU 记录真实工具名（`invoke_tool` 不进入 `lruToolNames`）；
    - 非法 `invoke_tool` 调用：历史原样保留、审批照常走 ApprovalPolicy 链（默认 AUTO
      放行、自定义策略可暂停审批）、执行返回 `call tool error! ...` 错误文本、不产生真实工具副作用；
    - 模型直接调用具体工具（绕过 `invoke_tool`，含固定与动态工具）：解包不拦截、执行阶段 `toolManager.support()` 基于
      ToolManager 全集正常判定 → 按现有路径执行成功，限额/LRU/熔断/环绕链原生生效；
    - `structureResultTool`、并行多工具调用、`load_tools_by_names` 后续轮进入尾消息正常；
    - 连续两轮同一参数工具调用：`echo_request_payload` 中封包字节一致（缓存前缀稳定验证）；
- `false`：
    - 请求 `tools`、消息列表、审批与执行行为与改造前一致（回归基线）；
    - `echo_request_payload` 中无封包视图与临时尾消息；
    - 直接注册 `DelegatingInvokeTools` 时可被模型直接调用（对比基线路径）；
- 事件对齐：`ASSISTANT` / `REQUEST_TOOL` / 审批 / `ECHO_TOOL` / `TOOL` 全部为真实工具，按 `callId` 关联一致。

---

## 13. 明确不改动的部分

- `HitlToolCallExecutor`（解包失败兜底复用其现有 catch → 错误文本机制，零代码改动）；
- `HitlAgent.applyToolCallApprovalGate` / `HitlPluginInvoker`（审批链 / 模型调用链 / 工具环绕链）；
- `HitlContextInjector`（含 `isFixedTool` 原实现）：**完全不动**
  ，固定工具扩展只通过 `HitlPluginCoordinator.collectFixedToolNames` 调用点替换实现；
- `LruToolFilter` / `ToolFilter` 的过滤/推荐逻辑与调用顺序（`invoke_tool` 保护依赖引擎 `filterTools` 保底恢复）；
- `HitlHistoryCompactor`（压缩/回收/合并逻辑）；
- 审批策略接口与默认策略、限额/熔断/LRU 计数逻辑；
- `ToolCallAround` / `ToolCallInterceptor` 链与 `ToolManager` 执行路径；
- `session.setToolList` 快照语义（仍为过滤后的源工具全集，不含结构化临时工具）；
- 事件总线事件类型定义（`DEFINITION_TOOL` 兜底补发逻辑复用现有实现）；
- `ToolCallRequest.rawRequest` 字段（本方案不使用，保留不动）。

---

## 14. 实施步骤

1. 修复 `LooseJsonSchemaValidator`（OBJECT 入口校验、required、错误信息）+ 补单元测试；
2. 新增 `InvokeToolDelegateHandler`（解析/校验/委托执行 + 静态 `parseAndValidate` 复用）+
   补单元测试；改造 `DelegatingInvokeTools` 为纯 schema 定义壳（当前实现仅作逻辑参考）；
3. 新增 `HitlDelegateCallSupport`（常量、ordered 序列化单例、固定判定、槽位类型辅助、解包、封包、重写、XML
   构造工具方法，转义复用 `XmlUtil`，已传递引入无需新增依赖）；
4. 修改 `PromptSlot`（枚举 → 接口）+ 新增 `PromptSlotType` / `StdPromptSlot`，迁移 9 处 `PromptSlot.XXX` 常量引用（见 9.3）；
5. 修改 `HitlAgentContext` 增加开关与固定工具名配置；
6. 修改 `HitlPluginCoordinator`（`collectFixedToolNames` 调用点替换 + `applyPromptContributors` 按槽位类型分流 + 排序
   Comparator 两级比较迁移）；
7. 修改 `HitlAgent.inferRound` 增加解包与 rewrite 两个调用点；
8. 编写 `enableDelegateCall` 开/关对比集成验证（含退化场景：未注册 `invoke_tool`、`enableMergeTopSystemMessage=true`
   、结构化输出、封包字节稳定性）；
9. 构建并发布 `i2f-ai-std` 新版本，应用侧按第 9.9 节注册工具。

风险提示（本期明确不处理）：结构化结果工具 uuid 对跨会话缓存的影响（第 11 章降级说明）；`InvokeToolDelegateHandler`
失败路径会以 `invoke_tool` 名义计入单工具限额/失败熔断（固定工具，影响可控，如需排除可后续在 `prepareCalls` 特判，本期不做）。
