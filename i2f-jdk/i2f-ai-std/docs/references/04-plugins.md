# 04 插件系统

## 设计目标

把 Agent 几乎所有可变行为抽象为**插件扩展点**:内置能力与业务扩展同构,
替换/增强互不干扰,便于按场景裁剪。

## 插件定义

`HitlAgentPlugin` 是所有插件的根接口:

| 字段         | 含义                        |
|------------|---------------------------|
| `name`     | 唯一名,同名后者覆盖前者              |
| `order`    | 执行顺序(升序)                  |
| `enabled`  | 开关                        |
| `failOpen` | 异常容错:true 时插件异常被隔离,不影响主流程 |

一个类可实现多个扩展点接口,从而同时参与多个阶段。

## 扩展点矩阵

| 类别  | 接口                      | 职责                                                    |
|-----|-------------------------|-------------------------------------------------------|
| 提示词 | `PromptContributor`     | 向指定槽位贡献提示词片段([05](05-prompt.md))                      |
| 消息  | `MessageCodec`          | 会话消息 ↔ 模型消息转换、深拷贝                                     |
| 消息  | `MessageLifecycleHook`  | 监听 `HitlMessageStage` 阶段钩子                            |
| 历史  | `HistoryCompressPolicy` | 决定是否压缩、产出 `CompressDecision`([07](07-compression.md)) |
| 历史  | `SummaryGenerator`      | 生成总结消息文案([07](07-compression.md))                     |
| 模型  | `ModelCallHook`         | 模型调用前后与流式增量钩子                                         |
| 模型  | `ModelCallAround`       | 模型调用环绕(可替换调用行为)                                       |
| 工具  | `ToolContributor`       | 每轮向工具列表贡献工具                                           |
| 工具  | `ToolFilter`            | 过滤/裁剪工具列表(LRU、保护名单)                                   |
| 工具  | `ToolCallAround`        | 工具调用环绕(可改写入参/结果)                                      |
| 审批  | `ApprovalPolicy`        | 判定工具调用是否需要人工审批([06](06-approval.md))                  |

消息阶段 `HitlMessageStage`(10 个):
`APPEND_ENQUEUED / INTERJECT_DELIVERED / HISTORY_READY / ASSISTANT_RECEIVED /
TOOL_REQUESTS_PARSED / TOOL_RESULT_APPENDED / HISTORY_COMPRESSED / HISTORY_ARCHIVED /
SUMMARY_RESOLVED / TURN_FINISHED`。

## 管线构建与合并优先级

`HitlAgent.buildPipeline(session)` 按以下顺序合并(低 → 高,**同名后者覆盖**):

1. 内置默认插件(`HitlBuiltinPlugins`);
2. 旧 API 适配器插件(`HitlLegacyAdapterPlugins`);
3. 容器插件(`runtime.plugins()`,如 Spring 容器收集);
4. Agent 级插件(`agent.plugins(...)`);
5. Session 级插件(会话内追加)。

```mermaid
flowchart LR
    A["内置插件<br/>(HitlBuiltinPlugins)"] --> B["旧 API 适配器<br/>(HitlLegacyAdapterPlugins)"]
    B --> C["容器插件<br/>(runtime.plugins())"]
    C --> D["Agent 级插件<br/>(agent.plugins())"]
    D --> E["Session 级插件<br/>(会话内追加)"]
    E --> F["HitlPipeline<br/>(不可变快照)"]
```

优先级由低到高,同名后者覆盖。

产物 `HitlPipeline` 是**不可变快照**,会话插件变化时(`pluginPipelineDirty`)重建。

## 排序与容错

- 同类插件按 `order` 升序执行;`PromptSection` 另有槽位排序规则([05](05-prompt.md));
- `HitlPluginSupport` 统一执行插件:按 `enabled` 过滤、按 `failOpen` 隔离异常。

## 内置插件

`HitlBuiltinPlugins`:

| 插件                                | 说明                                          |
|-----------------------------------|---------------------------------------------|
| `DynamicToolPromptContributor`    | 注入动态工具加载说明提示词                               |
| `SkillListPromptContributor`      | 注入技能清单                                      |
| `SkillRecommendPromptContributor` | 注入技能语义推荐                                    |
| `PositiveRagPromptContributor`    | 注入 RAG 正向检索素材                               |
| `LruToolFilter`                   | LRU 工具裁剪与语义推荐(order=1000,[08](08-tools.md)) |
| `DefaultHistoryCompressPolicy`    | 默认压缩策略(order=1000,[07](07-compression.md))  |

`HitlLegacyAdapterPlugins`:把早期三个会话级 API 适配为插件——

| 旧 API                                                          | 适配为                 |
|----------------------------------------------------------------|---------------------|
| `session.promptInjector`(`HitlPromptInjector`)                 | `PromptContributor` |
| `ctx.toolCallApprovalStrategy`(`HitlToolCallApprovalStrategy`) | `ApprovalPolicy`    |
| `ctx.toolCallInterceptor`(`HitlToolCallInterceptor`)           | `ToolCallAround`    |

## 自定义插件示例

```java
public class MyPromptContributor implements PromptContributor {
    @Override
    public List<PromptSection> contribute(HitlTurnContext turn) {
        return List.of(PromptSection.of(StdPromptSlot.DYNAMIC_TURN,
                0, "当前用户偏好:简洁回答。", HitlAgentEventType.ECHO_SYSTEM_INJECT));
    }
}

// 注册到 Agent 级,同名覆盖任何来源的同名插件
agent.

addPlugin(new MyPromptContributor());
```

## 典型组合场景

| 场景      | 需要的扩展点                                        |
|---------|-----------------------------------------------|
| 接入新模型   | `ModelCallHook`(改请求头/参数)、`MessageCodec`(消息转换) |
| 审计工具调用  | `ToolCallAround`(记录入参/结果)                     |
| 裁剪工具集   | `ToolFilter`(按名称/标签过滤,保护名单)                   |
| 自定义审批   | `ApprovalPolicy`(按工具/标签/入参判定)                 |
| 注入业务提示词 | `PromptContributor`(指定槽位)                     |
