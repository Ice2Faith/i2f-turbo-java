# 06 审批系统(HITL)

## 目的

把"危险操作的人工决策"嵌入推理循环:写操作、敏感操作、高成本操作等,
先审批后执行。这是 HITL(Human-In-The-Loop)的核心体现。

## ApprovalPolicy 契约

```java
boolean needApproval(HitlTurnContext ctx, ToolCallRequest call, ToolDefinition def);
```

- 多个策略**依次询问,任一返回 true 即需要审批**(只能收紧,不能放宽);
- 策略异常按 **fail-closed** 处理(视为需审批);
- `def` 可能为 null(工具定义未命中),按需审批。

## 默认策略:标签放行

`HitlAgent.DEFAULT_TOOL_CALL_APPROVAL_STRATEGY = AnyTagAllowHitlToolCallApprovalStrategy([AiTags.AUTO_VALUE])`:

- 工具定义存在且**至少命中一个允许标签**(默认 `auto`)→ 自动放行,不审批;
- 工具定义为 null、无标签或未命中允许标签 → **需要审批**(fail-closed)。

因此工具标注 `@Tool(tags = {"auto", "readonly"})` 即可免审批;
不标注或标注 `human` 等标签则每次调用都需人工确认。

## 审批门流程(applyToolCallApprovalGate)

每轮模型产出工具调用后:

1. 提取本轮待执行的工具调用;
2. 逐条过 `ApprovalPolicy` 链;
3. **存在需审批项** → 预置全量审批表(全部项预审批 `reject=true`)→
   运行状态置 `approval` → 发出 `action_approval_required` 事件 → **暂停驱动**;
4. 全部放行 → 继续执行。

```mermaid
flowchart TD
    A[模型产出工具调用] --> B[逐条过 ApprovalPolicy 链]
    B --> C{"存在需审批项?"}
    C -->|"否"| D[执行全部工具调用]
    C -->|"是"| E["预置全量审批表(reject=true)"]
    E --> F["runStatus=approval"]
    F --> G[发射 action_approval_required]
    G --> H[暂停驱动,等待人工决议]
    H --> I["resolveApproval(session, approvals)"]
    I --> J{"决议内容?"}
    J -->|"批准项"| K[执行工具调用]
    J -->|"拒绝项"| L[回填拒绝占位文本]
    K --> M[resume 续跑]
    L --> M
```

审批暂停期间追加消息只入队不续跑([01](01-architecture.md) 单飞驱动)。

## 人工决议(resolveApproval)

```java
List<HitlToolCallApproval> approvals = new ArrayList<>();
// id 对应 action_approval_required 事件中 ToolCallRequest.id
approvals.

add(new HitlToolCallApproval().

setId(toolCallId).

setReject(false));
        approvals.

add(new HitlToolCallApproval().

setId(otherId).

setReject(true).

setRejectReason("用户拒绝"));

        agent.

resolveApproval(session, approvals);
```

| 字段             | 含义                              |
|----------------|---------------------------------|
| `id`           | 工具调用标识(对应 `ToolCallRequest.id`) |
| `reject`       | 是否拒绝执行                          |
| `rejectReason` | 拒绝原因(拒绝时回填给模型，可以依据此引导模型走向正确方向)  |

- 审批结论**回填**后自动 `resume` 续跑;
- **拒绝项不回填工具结果**,而是回填拒绝占位文本,模型据此调整;
- 审批表**只活一轮**,下轮重新评估。

## 标签体系(AiTags)

工具定义携带标签,供审批、暴露过滤、LRU 等多处使用:

| 分类      | 标签示例                                                                                    |
|---------|-----------------------------------------------------------------------------------------|
| 执行控制    | `retryable`(可重试)                                                                        |
| 敏感度与副作用 | `readonly`、`writable`、`executable`                                                      |
| 网络边界    | `public_net`、`private_net`、`intranet_only`                                              |
| 人机协同    | `human`、`sandbox`、`auto`                                                                |
| 数据安全    | `sensible`、`auth`、`secret`                                                              |
| 资源成本    | `high_cost`、`slow_exec`、`rate_limited`                                                  |
| 基础分类    | `datetime`、`file`、`database`、`os`、`command`、`web`、`math`、`script`、`rag`、`skill`、`mcp` 等 |

## 自定义审批示例

```java
// 写操作一律审批
public class WritableApprovalPolicy implements ApprovalPolicy {
    @Override
    public boolean needApproval(HitlTurnContext ctx, ToolCallRequest call, ToolDefinition def) {
        return def != null && def.getTags() != null
                && def.getTags().contains(AiTags.WRITABLE.tag());
    }
}

// 会话级注入(或经 agent.addPlugin 全局注入)
session.

addPlugin(new WritableApprovalPolicy());
```

## 相关配置与扩展点

| 项                              | 说明                                                                                       |
|--------------------------------|------------------------------------------------------------------------------------------|
| `ctx.toolCallApprovalStrategy` | 旧 API 策略,经适配器转 `ApprovalPolicy`([04](04-plugins.md))                                     |
| `ApprovalPolicy` 插件            | 推荐的新扩展点,可多个叠加、failOpen 可控                                                                |
| 声明式服务                          | `@AiService` 代理在审批暂停时抛出异常携带会话,人工决议后重放([10](10-services.md))                              |
| 事件                             | `action_approval_required` 携带待审批列表;`action_run_status` 通知状态切换([11](11-observability.md)) |
