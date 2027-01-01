# 10 声明式服务(@AiService)

## 定位

把一个 Java 接口**声明**为 AI 服务,由 `HitlServices.create` 生成 JDK 动态代理,
底层由 `HitlAgent` 驱动。业务代码只写接口,不接触会话细节。

```mermaid
sequenceDiagram
    participant BIZ as "业务代码"
    participant PXY as "JDK 动态代理"
    participant AGENT as "HitlAgent"

    BIZ->>PXY: "orderProcess(question, orderId)"
    PXY->>PXY: "解析 @AiService / @AiUser / @AiParam"
    PXY->>PXY: "构建请求级 ToolManager(default 方法工具 + @AiTools)"
    PXY->>AGENT: "createSession + append 驱动"
    AGENT-->>PXY: "finish:返回结果"
    PXY-->>BIZ: "String / 结构化结果"
    AGENT-->>PXY: "approval / summary_done / error 等"
    PXY-->>BIZ: "抛出 HitlServiceException(携带 session)"
```

## 契约要点

| 要素              | 含义                                                       |
|-----------------|----------------------------------------------------------|
| `@AiService`    | 标注服务接口(`enable / agent / tools / skills` 可指定装配)          |
| 接口方法            | 一次方法调用 = 一轮对话驱动(同步阻塞到结束或暂停点)                             |
| 接口 `default` 方法 | 自动成为供模型调用的**工具**(`@Tool` 标注,`@ToolParam` 标注参数)           |
| 方法参数            | 请求级注入:`@AiUser`(用户消息)、`@AiSystem`(系统提示)、`@AiParam`(业务参数) |
| 返回类型            | 字符串直接返回;复杂类型走**结构化输出**(模型产出 `HitlStructureResult` 再转换)   |

## 示例

```java

@AiService(
        agent = {@AiAgents(clazz = HitlAgent.class)},
        tools = {@AiTools(value = {"datetimeTools"})})
public interface SampleAiService {

    @AiAgents(value = "orderAgent")
    @AiSystem("根据要求对订单进行处理")
    @AiTools(value = {"userTools"})
    String orderProcess(@AiUser String question,
                        @AiParam(value = "orderId", description = "订单号") String orderId);

    @Tool(tags = {AiTags.WRITABLE_VALUE, AiTags.SENSIBLE_VALUE}, description = "撤销订单")
    default String cancelOrder(@ToolParam(description = "订单号") String orderId) {
        return "撤销成功";
    }
}
```

## 异常语义(HitlServiceException)

代理方法**只在会话 finish 时返回结果**;以下状态统一抛出
`HitlServiceException`,并携带运行现场供恢复处理:

| 运行状态                      | 异常消息要点                                                          |
|---------------------------|-----------------------------------------------------------------|
| `error`                   | 携带 `session.getErrorMessage()`                                  |
| `approval`                | 工具审批暂停,声明式服务不支持等待,抛出后由调用方按 `session` 人工决议([06](06-approval.md)) |
| `summary_done`            | 总结暂停,不支持等待                                                      |
| `interrupted` / `limited` | 中断/限额终止                                                         |

`HitlServiceException` 携带三件套:

- `getSession()`:`HitlAgentSession` 会话数据面(可继续 `resume / resolveApproval`);
- `getProxyHandler()`:代理处理器;
- `getToolManager()`:请求级工具管理器(`HitlServiceToolManager`)。

## 请求级工具管理

每次方法调用会构造**请求级工具管理器**,把接口 default 方法工具与
`@AiTools` 引用的容器工具合并,仅本轮可见,天然隔离不同服务的工具集。

## 其他注解

`@AiAgents`(指定 Agent,类/名)、`@AiTools`(引入容器工具)、`@AiSkills`(引入技能)、
`@AiUser / @AiSystem / @AiParam`(参数注入)。

## SpringBoot 自动扫描

`i2f-springboot-ai-starter` 的 `HitlServiceProxyInterfaceAutoConfiguration` 自动扫描
`@AiService` 接口并注册为 Bean(惰性初始化,bean 名 = 接口名首字母小写):

- 扫描包:`i2f.springboot.ai.proxy.service-packages`;
- 未配置时默认扫描 `**.ai.**` 与 `**.service.**`;
- 注入 `HitlAgent` Bean 与工具 Bean 均从容器解析。

详见 [13-springboot-integration](13-springboot-integration.md)。
