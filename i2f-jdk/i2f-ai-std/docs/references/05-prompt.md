# 05 提示词槽位与动态注入

## 槽位模型

系统提示词不再是"一块固定文本",而是由多个插件贡献的**带槽位片段**,
引擎统一装配到本轮模型请求的系统消息前缀中:

- `PromptContributor.contribute(turn)` 返回 `List<PromptSection>`;
- `PromptSection` = 槽位(`slot`)+ 同槽位排序(`order`)+ 内容(`content`)+ 回显事件(`eventType`);
- 引擎按 `(slot.ordinal(), order, 注册顺序)` **稳定排序**后重建系统消息前缀;
- 插件禁止直接操作模型请求消息列表头部位置,只允许经槽位贡献。

## 标准槽位(StdPromptSlot)

枚举声明顺序即同类型内标准槽位的装配顺序:**越稳定的内容越靠前以命中 KV Cache,
越动态的内容越靠近对话消息**。

| 槽位                | 类型      | 含义                                              |
|-------------------|---------|-------------------------------------------------|
| `STABLE_SYSTEM`   | STABLE  | 稳定系统提示词(最靠近列表头,可被 `mergeTopSystemMessage` 置顶合并) |
| `TOOL_DYNAMIC`    | STABLE  | 动态工具加载提示(静态文本)                                  |
| `SKILL_LIST`      | DYNAMIC | 技能清单                                            |
| `SKILL_RECOMMEND` | DYNAMIC | 技能语义推荐                                          |
| `RAG_POSITIVE`    | DYNAMIC | 主动 RAG 检索结果                                     |
| `DYNAMIC_TURN`    | DYNAMIC | 外部/每轮动态提示词(最靠近对话消息)                             |

```mermaid
flowchart LR
    subgraph HEAD["STABLE 区(头部,命中 KV Cache)"]
        A["STABLE_SYSTEM"]
        B["TOOL_DYNAMIC"]
    end
    subgraph TAIL["DYNAMIC 区(贴近对话,引导力最强)"]
        C["SKILL_LIST"]
        D["SKILL_RECOMMEND"]
        E["RAG_POSITIVE"]
        F["DYNAMIC_TURN"]
    end
    A --> B
    C --> D --> E --> F
    HEAD --> TAIL
```

按 `(slot.ordinal(), order, 注册顺序)` 稳定排序装配。

- **STABLE 区**(头部):内容稳定,利于 KV Cache 复用,提升性能;
- **DYNAMIC 区**(尾部):每轮可能变化,贴近对话,对模型的引导力最强。

## 谁在注入

| 来源                  | 槽位                             | 机制                                                                  |
|---------------------|--------------------------------|---------------------------------------------------------------------|
| 业务系统提示词             | `STABLE_SYSTEM`                | 初始 system 消息 / 自定义 `PromptContributor`                              |
| 动态工具加载说明            | `TOOL_DYNAMIC`                 | 内置 `DynamicToolPromptContributor`([08](08-tools.md))                |
| 技能清单/推荐             | `SKILL_LIST / SKILL_RECOMMEND` | 内置 `SkillListPromptContributor` / `SkillRecommendPromptContributor` |
| RAG 正向素材            | `RAG_POSITIVE`                 | 内置 `PositiveRagPromptContributor`                                   |
| 委托调用收集的动态 system 槽位 | 尾部 `system-reminders`          | `HitlDelegateCallSupport`([08](08-tools.md),见下节)                    |
| 会话级旧 API            | `DYNAMIC_TURN`                 | `session.promptInjector` 经适配器插件注入                                   |

## KV Cache 优化:委托调用的尾部消息

委托调用([08](08-tools.md))要求模型能看到"本轮可委托的动态工具集"与"被委托工具注入的 system 说明",
这些内容**每轮可能变化**,直接注入头部系统提示词会让前缀每轮漂移、前缀 KV Cache 全部失效。
因此框架采取"**头部放稳定、动态走尾消息**"策略:

- **头部只放稳定内容**:STABLE 区(`STABLE_SYSTEM` / `TOOL_DYNAMIC`)跨轮不变,推理服务可复用前缀 KV Cache;
- **动态内容合并为尾消息**:动态工具定义与动态 system 槽位由 `HitlDelegateCallSupport` 收集
  (`collectDynamicSystemSection` 写入 turn extensions),在 rewrite 阶段合并成一条紧贴对话的 system 尾消息,
  结构为 `<runtime-context>` 根节点:
    - `<context-rule>`:固定指令文本(说明如何调用固定工具 `invoke_tool`);
    - `<tool-definitions>/<tool>`:动态工具的 name/description + parameters JSON Schema;
    - `<system-reminders>/<system>`:被委托工具注入的动态 system 说明;
- **字节稳定性双保险**:
    - `PROMPT_SECTION_COMPARATOR` 四级排序(槽位类型 STABLE 前/DYNAMIC 后 → 标准槽位声明序 → 自定义槽位字典序 → 同槽位
      order),保证片段装配顺序跨轮稳定;
    - 封包/解包使用独立 ordered 序列化器(Map 键按字典序输出),保证参数 JSON 跨轮字节一致。

## 回显事件

每个片段可声明 `eventType`(默认 `echo_system_inject`),装配后发出,
便于前端展示"注入了什么":

- `echo_system_inject`:通用提示词注入回显;
- `echo_skill`:技能相关注入;
- `echo_dynamic_tool`:动态工具相关注入;
- `echo_lru_tools`:LRU 工具裁剪/推荐回显;
- `echo_request_payload`:完整模型请求报文回显(调试)。

## 自定义注入示例

```java
// 每轮注入一条业务提示词,走 DYNAMIC_TURN 槽位,最靠近对话
public class BizPromptContributor implements PromptContributor {
    @Override
    public List<PromptSection> contribute(HitlTurnContext turn) {
        return List.of(
                PromptSection.of(StdPromptSlot.STABLE_SYSTEM,
                        0, "你是企业客服助手。", HitlAgentEventType.ECHO_SYSTEM_INJECT),
                PromptSection.of(StdPromptSlot.DYNAMIC_TURN,
                        0, "本轮用户等级:VIP。", HitlAgentEventType.ECHO_SYSTEM_INJECT)
        );
    }
}
```

## 与历史压缩的配合

被压缩的 system 消息不会丢失语义:总结模式下由 `SummaryGenerator` 产出总结,
历史 system 置顶合并由 `enableMergeTopSystemMessage` 控制([07](07-compression.md))。
