# 07 会话压缩与总结

## 目的

长会话不裁剪会超出模型上下文窗口;压缩机制在"保持语义"与"控制 token"之间权衡。

## 触发

每轮结束后对历史做**尾部扫描**,达到 `maxHistoryCount`(默认 30)时触发压缩。

## 默认策略:DefaultHistoryCompressPolicy(order=1000)

由 `HistoryCompressPolicy.decide(...)` 产出 `CompressDecision`:

| 字段               | 含义                    |
|------------------|-----------------------|
| `triggered`      | 是否触发压缩                |
| `messageList`    | 压缩后的历史消息              |
| `summaryMessage` | 总结消息(总结模式时非空)         |
| `pauseAfter`     | 压缩后是否暂停(summary_done) |
| `reason`         | 触发原因(用于事件回显)          |

两种模式:

- **总结模式**(`enableSummaryHistory` + `SummaryGenerator`):
  生成 `summary` 类型消息插入历史,并清除最后一条 assistant 的 tool_calls;
- **截断模式**(`enableTruncateHistory`):
  保留首条 system、首条 user、末条 user,丢弃其余。

```mermaid
flowchart TD
    A[每轮结束,尾部扫描历史] --> B{"达到 maxHistoryCount?"}
    B -->|"否"| C([finish])
    B -->|"是"| D[孤儿裁剪 + 置顶合并]
    D --> E{"压缩模式"}
    E -->|"总结模式"| F["SummaryGenerator 生成 summary 消息"]
    E -->|"截断模式"| G["保留首 system / 首 user / 末 user"]
    F --> H["被丢弃消息深拷贝归档(historyList)"]
    G --> H
    H --> I["runStatus=summary_done"]
    I --> J{"enableAutoContinueSummary?"}
    J -->|"是"| K[自动续跑]
    J -->|"否"| L["等待 resume / complete"]
```

## 总结后动作

- `runStatus = summary_done` 暂停,等待人工 `resume` / `complete`;
- `enableAutoContinueSummary = true` 时自动续跑;
- 发出 `action_summary_done` 事件,携带总结文案。

## 归档与回收

- **归档**:`enableKeepHistoryList = true` 时,被丢弃消息**深拷贝**进 `session.historyList`,
  完整历史仍可追溯;
- **回收**:`ref://` 协议 + `RecycleTools` / `session.recycleMap`,把长内容(如图片、大文本)
  换出为引用,需要时按引用取回;
- **孤儿裁剪**:压缩前先 `trimHeadUnpairedToolCalls`,保证头部不存在未配对工具调用;
- **置顶合并**:`enableMergeTopSystemMessage` 将头部多条 system 合并为一条,
  与总结消息共存时保持协议合法。

## 扩展点

| 扩展点                     | 粒度                                                   |
|-------------------------|------------------------------------------------------|
| `HistoryCompressPolicy` | 整体替换压缩策略(含是否压缩、怎么截断、是否暂停)                            |
| `SummaryGenerator`      | 仅替换总结摘要消息的生成方式(如摘要提示词/来源);总结结果的重组仍由引擎完成,返回 null 回退内置 |

## 自定义示例

```java
// 自定义总结:自定义摘要消息的生成方式
public class MySummaryGenerator implements SummaryGenerator {
    @Override
    public HitlMessage generate(HitlTurnContext ctx) {
        // 返回 null 时回退内置摘要消息;总结结果的重组仍由引擎完成
        return HitlMessage.fromSummary(false);
    }
}

session.

addPlugin(new MySummaryGenerator());
```

## 与审批、结构化输出的顺序

单轮收尾顺序:推理完成 → 结构化结果处理 → **历史压缩** → finish / summary_done。
压缩触发的暂停不影响当前回复,只影响下一轮续跑入口([01](01-architecture.md))。
