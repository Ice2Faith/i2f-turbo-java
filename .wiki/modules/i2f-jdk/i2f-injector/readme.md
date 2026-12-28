# i2f-injector 通用依赖注入器

> 框架无关的 Bean/参数注入器——`Injector` 支持构造器（最大参数 public 构造器）、setter、字段三类对象注入，统一从 `IContext`（容器
> Bean）与 `IEnvironment`（环境属性，经 `Binder` 多风格绑定）取值，提供 `@CtxInject`/`@CtxQualifier`/`@EnvValue` 注解、参数列表注入（
`injectParameters`/`prepareParameterArgs`）与 `@PostConstruct`/`@PreDestroy` 生命周期回调；被
`i2f-spring-core.SpringInjector` 继承以适配 Spring 的 `@Autowired`/`@Qualifier`/`@Value`/`InitializingBean`。

## 模块路径

`i2f-jdk/i2f-injector`（artifactId `i2f-injector`，groupId 继承 `i2f.turbo`，版本 `1.0-jdk8`）。

子包结构：`i2f.inject`（`Injector`）、`i2f.inject.annotaions`（3 个注解）、`i2f.inject.data`（3 个定义/结果数据类），共 7 个源文件约
580 行，无单元测试。

## 模块依赖

| 依赖                               | 版本来源             | scope        | 说明                                                                                  |
|----------------------------------|------------------|--------------|-------------------------------------------------------------------------------------|
| `org.projectlombok:lombok`       | 根 DM             | 默认(provided) | `@Data`/`@NoArgsConstructor`（3 个 data 类）                                            |
| `i2f.turbo:i2f-environment-impl` | `${i2f.version}` | compile      | `Binder` 属性绑定、`IEnvironment` 环境契约（经 environment-std 传递）                             |
| `i2f.turbo:i2f-context-std`      | `${i2f.version}` | compile      | `IContext`/`INamingContext` Bean 容器契约                                               |
| `i2f.turbo:i2f-reflect`          | `${i2f.version}` | compile      | `ReflectResolver` 反射、`RichConverter` 类型转换、`Visitor` 路径取值                            |
| `i2f.turbo:i2f-convert`          | `${i2f.version}` | compile      | 声明依赖，源码无直接 import（类型转换经 `RichConverter` 间接使用）                                       |
| `javax.annotation.*`             | JDK8 内置          | 运行期          | `@Resource`/`@PostConstruct`/`@PreDestroy` 识别；JDK11+ 运行需额外引入 `javax.annotation-api` |

模块在 root POM 的 `dependencyManagement` 中登记，`i2f-jdk/pom.xml` 注册为子模块，`i2f-jdk-all` 聚合引入，`i2f-spring-core`
compile 依赖。

## 模块设计

```mermaid
flowchart TD
    subgraph CONTRACT["i2f 契约层"]
        CTX["IContext / INamingContext\n容器 Bean 查询"]
        ENV["IEnvironment + Binder\n环境属性/对象绑定"]
    end
    subgraph INJ["i2f-injector"]
        ANN["注解 annotaions\n@CtxInject @CtxQualifier @EnvValue"]
        DATA["数据 data\nRequireBeanDefinition\nRequirePropertyDefinition\nParameterInjectResult"]
        INJECTOR["Injector\n构造器/setter/字段注入\n参数注入 + 生命周期"]
    end
    subgraph SPRING["i2f-spring-core"]
        SI["SpringInjector extends Injector\n@Autowired/@Qualifier/@Value\nInitializingBean + 参数名发现"]
    end
    CTX --> INJECTOR
    ENV --> INJECTOR
    ANN --> INJECTOR
    DATA --> INJECTOR
    INJECTOR -->|protected 扩展点| SI
```

| 类/注解                        | 行数  | 类型                                                        | 职责                                                                                                                     |
|-----------------------------|-----|-----------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------|
| `Injector`                  | 464 | `public class`                                            | 注入主流程：对象构造与三类注入、参数列表注入、生命周期回调、Bean/属性解析与转换                                                                             |
| `CtxInject`                 | 21  | `@interface`（`PARAMETER`/`FIELD`，`RUNTIME`）               | 标记需要从容器注入 Bean；`boolean required() default true`                                                                       |
| `CtxQualifier`              | 21  | `@interface`（`PARAMETER`/`FIELD`，`RUNTIME`）               | 指定 Bean 名称（配合 `INamingContext` 按名解析）                                                                                   |
| `EnvValue`                  | 25  | `@interface`（`FIELD`/`PARAMETER`，`RUNTIME`，`@Documented`） | 从环境取属性，`value` 语法与 Spring `@Value` 一致：`${propertyName:defaultValue}`，支持复杂类型绑定（语义类似 `@ConfigurationProperties(prefix)`） |
| `RequireBeanDefinition`     | 17  | `@Data @NoArgsConstructor`                                | Bean 依赖定义：`name`/`type`/`require`                                                                                      |
| `RequirePropertyDefinition` | 16  | `@Data @NoArgsConstructor`                                | 属性依赖定义：`name`/`defVal`                                                                                                 |
| `ParameterInjectResult`     | 16  | `@Data @NoArgsConstructor`                                | 参数注入结果：`needInject`（是否需要注入）与 `args`（注入后的实参数组）                                                                          |

**关键设计模式**：

- **模板方法**：`parseRequireBean(Field/Parameter)`、`parseRequireProperty(AnnotatedElement)`、
  `extractParameterVisitExpression(Parameter)`、`postConstruct`/`preDestroy` 均为 `protected`/可覆写方法，
  `i2f-spring-core.SpringInjector` 通过覆写它们接入 Spring 注解与参数名发现。
- **策略分派**：`bindProperty`/`getBean` 按 `RequireBeanDefinition`/`RequirePropertyDefinition` 区分容器注入与环境注入；
  `bind` 转换由 `Binder` 与 `RichConverter` 完成。
- **访客取值**：`prepareParameterArgs` 使用 `Visitor.visit(表达式, rootObject)` 从根对象按路径求值，用于动态代理方法参数的默认填充。

## 模块目的

为不依赖 Spring 的 i2f 生态（jdk/extension/springboot 内部组件、动态代理框架、脚本执行器等）提供轻量、统一的依赖注入能力：

1. 将「容器 Bean 注入」与「环境属性注入」统一到一个 `Injector`，屏蔽 `IContext`/`IEnvironment` 的具体实现。
2. 支持对象构造期（最大参数构造器）、属性赋值期（setter/字段）与生命周期期（`@PostConstruct`/`@PreDestroy`）的完整注入流程。
3. 支持方法/构造器参数列表注入与基于根对象的参数求值，供代理与动态调用场景直接复用。
4. 作为框架适配基座，用最少覆写接入 Spring 注解体系（见 `SpringInjector`）。

## 模块功能

### 对象注入

- **`<T> T inject(Class<T> type, IContext ctx, IEnvironment env, boolean ignoreMissing)`**：
    1. 取 `type` 的全部 `public` 构造器，按参数个数升序排序后选中**参数最多**的构造器；
    2. 若参数数 > 0，调用 `injectParameters(constructor, ctx, env, false, ignoreMissing)`；
    3. 仅当结果 `needInject == true` 时用注入后的参数 `constructor.newInstance(args)` 实例化；
    4. 否则退化为 `ReflectResolver.getInstance(type)`（无参默认方式）；
    5. 对实例继续执行 `inject(obj, ctx, env, ignoreMissing)`，返回实例。
- **`Object inject(Object obj, IContext ctx, IEnvironment env, boolean ignoreMissing)`**：
    - **setter 注入**：遍历 `ReflectResolver.getMethods(clazz)` 中所有非静态、返回 `void`/`Void`、参数数 > 0 的方法，调用
      `injectParameters(method, ctx, env, false, ignoreMissing)`；`needInject == true` 时
      `ReflectResolver.invokeMethodeDirect(obj, method, args)`。
    - **字段注入**（遍历非静态字段）：
        1. `parseRequireBean(field)` 命中（`@CtxInject` 或 `@Resource`）→ `getBean(def, ctx)`：若 Bean 为 null
           且字段已有旧值则跳过；若仍为 null 且 `require && !ignoreMissing` 抛
           `IllegalArgumentException("missing bean ... on field ...")`；否则非 null 时 `ReflectResolver.valueSet` 写入。
        2. `parseRequireProperty(field)` 命中（`@EnvValue`）→ `bindProperty(propDef, field.getGenericType(), env)`（内部
           `new Binder().bind(name, type, env)`，null 时回退 `defVal`）；若 value 为 null 且无 `defVal` 且 `!ignoreMissing`
           抛 `IllegalArgumentException("missing property ... on field ...")`；写入前再做
           `RichConverter.convert2Type(value, genericType)`（异常空 catch 忽略）。
        3. 均未命中：字段当前值为 null 时尝试 `ctx.getBean(field.getType())`，非 null 即写入（异常空 catch 忽略）。

### 参数注入

- **`injectParameters(Method/Constructor, ctx, env, forceInject, ignoreMissing)`**：委托到数组版本，
  `parameterValueSupplier` 为 null。
- **
  `injectParameters(Parameter[] parameters, IContext ctx, IEnvironment env, boolean forceInject, boolean ignoreMissing, Function<Parameter, Object> parameterValueSupplier)`
  **：
    1. 第一遍扫描每个参数：`parseRequireBean(parameter)` / `parseRequireProperty(parameter)` 生成待注射列表；只要存在任一注解参数则
       `needInject = true`。
    2. 当 `needInject || forceInject` 时逐参构造实参：
        - Bean 定义：`getBean(def, ctx)`；缺失且 required 且 `!ignoreMissing` 抛
          `IllegalArgumentException("missing bean ... at parameter[i] , on ...")`。
        - 属性定义：`bindProperty(propDef, item.getType(), env)`；缺失且无默认值且 `!ignoreMissing` 抛
          `"missing property ... at parameter[i] , on ..."`；非 null 时 `RichConverter.convert2Type`。
        - 无注解参数：若未提供 `parameterValueSupplier`，先 `ctx.getBean(item.getType())`，仍为 null 且 `!ignoreMissing` 抛
          `"missing value  at parameter[i] , on ..."`；提供 supplier 时最终 `val = supplier.apply(item)` 覆盖。
        - 最终所有实参经 `RichConverter.convert(val, item.getType())` 转换。
    3. 返回 `ParameterInjectResult{needInject, args}`。
- **`Object[] prepareParameterArgs(Parameter[] parameters, IContext ctx, IEnvironment env, Object rootObject)`**：以
  `forceInject=true, ignoreMissing=true` 调用 `injectParameters`，并传入
  `parameterValueSupplier = e -> Visitor.visit(extractParameterVisitExpression(e), rootObject).get()`
  ；用于从根对象按参数名路径填充代理方法实参。
- **`extractParameterVisitExpression(Parameter)`**：默认返回 `parameter.getName()`（编译需 `-parameters`，否则通常为 `arg0`
  ）；Spring 适配版通过 `LocalVariableTableParameterNameDiscoverer` 还原真实参数名。

### 生命周期回调

- **`postConstruct(Object obj, IContext ctx, IEnvironment env)`**：遍历非静态方法，识别带 `javax.annotation.PostConstruct`
  的方法；有参方法用 `injectParameters(method, ctx, env, true, false)` 强制注入后调用，无参方法直接调用；返回对象本身。
- **`preDestroy(Object obj, IContext ctx, IEnvironment env)`**：同上，识别 `javax.annotation.PreDestroy`。

### Bean/属性解析与转换

- **`getBean(RequireBeanDefinition def, IContext ctx)`**：`name` 非空且 `ctx instanceof INamingContext` 时优先
  `namingCtx.getBean(name)`（按名查找，未命中不回落）；否则 `ctx.getBean(def.getType())`；异常返回 null。
- **`getProperty(RequirePropertyDefinition def, IEnvironment env)`**：`new Binder().getProperty(name, env)`，为 null 时返回
  `defVal`；异常返回 null。
- **`bindProperty(RequirePropertyDefinition def, Type type, IEnvironment env)`**：`new Binder().bind(name, type, env)`，返回
  null 时回退 `defVal`；异常返回 null。
- **`parseRequireProperty(String value)`**（protected）：trim → 若以 `${` 开头则去掉 `${` 与末尾 `}` → 按首个 `:` 拆分出
  `name` 与 `defVal` → 空值返回 null。
- **`parseRequireProperty(AnnotatedElement elem)`**（protected）：读取 `@EnvValue` 并解析。
- **`parseRequireBean(Field field)`**（protected）：检查 `@CtxInject`/`@Resource`；`required` 默认 true（
  `@CtxInject.required` 可覆盖）；名称取 `@CtxQualifier.value()`。
- **`parseRequireBean(Parameter parameter)`**（protected）：仅识别 `@CtxInject` 与 `@CtxQualifier`。

## 模块主要使用方法

### 1. 定义可注入的 Bean

```java
public class OrderService {
    private final OrderDao orderDao;        // 构造器注入

    @CtxInject                               // 字段注入（按类型）
    private PayService payService;

    @CtxInject
    @CtxQualifier("alipayPayService")        // 按名注入（ctx 需实现 INamingContext）
    private PayService alipayPayService;

    @EnvValue("${order.timeout:30}")         // 环境属性注入，带默认值
    private Integer timeout;

    @EnvValue("order.properties")            // 复杂对象绑定：等价于按 prefix 绑定 OrderProperties
    private OrderProperties properties;

    public OrderService(@CtxInject OrderDao orderDao) {
        this.orderDao = orderDao;
    }

    @CtxInject
    public void setAuditService(@CtxQualifier("auditService") AuditService auditService) {
        // setter 注入：方法参数需标注 @CtxInject 等注解
    }

    @PostConstruct
    public void init(@EnvValue("${order.channel:web}") String channel) {
        // 生命周期方法同样支持参数注入
    }

    @PreDestroy
    public void destroy() {
    }
}
```

### 2. 执行注入与生命周期

```java
Injector injector = new Injector();
IContext ctx = new ListableNamingContext();       // 任意 IContext/INamingContext 实现
IEnvironment env = new ListableDelegateEnvironment();

OrderService service = injector.inject(OrderService.class, ctx, env, false);
injector.

postConstruct(service, ctx, env);
// ... 使用后
injector.

preDestroy(service, ctx, env);
```

### 3. 代理方法参数填充

```java
// 方式一：按注解从容器/环境注入方法实参
ParameterInjectResult result = injector.injectParameters(method, ctx, env, true, true);
Object ret = method.invoke(targetObj, result.getArgs());

// 方式二：按参数名从根对象（如请求 DTO）的路由路径求值
Object[] args = injector.prepareParameterArgs(method.getParameters(), ctx, env, rootObject);
```

### 4. 与 Spring 适配

`i2f-spring-core` 提供 `SpringInjector extends Injector`，可直接用于 Spring 容器对象与普通 Bean 的注入：

```java
SpringInjector springInjector = new SpringInjector();
MyBean bean = springInjector.inject(MyBean.class, springContext, springEnvironment, false);
```

其覆写点包括：`@Autowired`/`@Qualifier`/`@Resource`（字段）、`@Autowired`/`@Qualifier`（参数）、`@Value`（兼容 `${name:default}`
与 `@EnvValue`）、`LocalVariableTableParameterNameDiscoverer` 参数名发现、`postConstruct` 追加
`InitializingBean.afterPropertiesSet()`。

## 模块特性总结

- **框架无关**：仅依赖 i2f 的 context-std、environment-impl、reflect，不绑定 Spring；Spring 适配在 `i2f-spring-core` 通过继承完成。
- **注入维度完整**：构造器（最大参数 public 构造器）、setter（void 有参方法）、字段（注解/自动按类型）、参数列表（方法/构造器/任意
  `Parameter[]`）、生命周期回调五类场景统一入口。
- **容器 + 环境双来源**：Bean 来自 `IContext`（可选 `INamingContext` 按名），配置来自 `IEnvironment`，复杂类型经 `Binder`
  绑定（与 Spring `@ConfigurationProperties` 类似的多风格键名回退）。
- **模板方法可扩展**：解析与参数表达式求值均为可覆写方法，便于接入其他框架注解（`@Inject`、Guice、JSR-330 等）。
- **无状态可复用**：`Injector` 无可变实例字段，可安全复用于多线程调用；`ParameterInjectResult` 等数据类每次调用新建。

## 模块瑕疵或错误

以下为静态识别（不实证运行）：

1. **包名拼写错误 `annotaions`**：注解包为 `i2f.inject.annotaions`（漏字母 `t`，应为 `annotations`），同仓
   `i2f.spring.enviroment` 也属此类拼写缺陷；当前已被 `Injector` 自身 import，对外暴露后修正成本高，建议尽快更名。

2. **`@Resource(name="xxx")` 名称被忽略**：`parseRequireBean(Field)` 识别 `@Resource` 存在但仍只从 `@CtxQualifier` 取名，
   `@Resource(name="orderDao")` 最终按字段类型查找 Bean；参数级 `parseRequireBean(Parameter)` 不识别 `@Resource`，仅识别
   `@CtxInject`；`SpringInjector` 存在相同行为。

3. **未注解字段隐式按类型回填**：字段注入的兜底分支对任何「当前值为 null 且非静态」的字段尝试
   `ctx.getBean(field.getType())` 并写入，不受 `ignoreMissing`/`required`
   控制，也不给出任何注解提示。可能导致意外注入（例如接口类型字段被容器中唯一实现覆盖）或不被使用者感知的副作用。

4. **绑定/转换异常被静默吞掉**：`bindProperty` 捕获所有异常返回 null，连 `defVal` 默认值也一并丢失；字段分支
   `RichConverter.convert2Type` 异常空 catch；未标注字段的自动注入异常也空 catch。结果表现为 `missing property` 或字段保持
   null，排障时无法区分「键不存在」与「绑定/转换抛错」。

5. **空字符串属性不回退默认值**：`Binder.getProperty` 与 `SystemAdditionalEnvironment` 对「存在但为空」的属性返回 `""` 而非
   null；`bindProperty` 仅在 `value == null` 时回退 `defVal`，因此空字符串属性不会使用默认值，而会被当作空串继续转换（数值类型最终可能为
   null/0）。

6. **构造器选择与 `needInject` 联动缺陷**：只选参数最多的 public 构造器；若该构造器参数均无注入注解，`injectParameters` 返回
   `needInject=false`，不会尝试其他构造器，直接退化为 `ReflectResolver.getInstance(type)`
   ；若目标类没有无参构造器（仅有参构造），或最大参数构造器含基本类型参数且 `ignoreMissing=true` 时缺失值传入 null（
   `newInstance` 抛 `IllegalArgumentException`），注入行为不直观。

7. **`parameterValueSupplier` 覆盖语义不透明**：`injectParameters` 中无注解参数在提供 supplier 时**跳过** `ctx.getBean`
   与缺失检查，最终直接 `supplier.apply(item)`；因此 supplier 的优先级高于容器 Bean，且若 supplier 返回 null，最终
   `RichConverter.convert(null, 基本类型)` 的结果不确定。`prepareParameterArgs` 即依赖该行为（`ignoreMissing=true`
   会把解析失败的表达式静默转为 null）。

8. **生命周期注解与顺序约束**：仅识别 `javax.annotation.PostConstruct`/`PreDestroy` 注解方法，不支持接口式
   `InitializingBean`/`DisposableBean`（`SpringInjector` 仅在 `postConstruct` 中补调
   `InitializingBean.afterPropertiesSet()`，`preDestroy` 未适配 `DisposableBean`）；多个生命周期方法按
   `ReflectResolver.getMethods` 返回 Map 的遍历顺序调用，无确定性排序保证；`postConstruct`/`preDestroy` 对有参方法使用
   `forceInject=true, ignoreMissing=false`，参数既非容器 Bean 也无环境属性时直接抛异常。

9. **`parseRequireProperty` 解析容错不足**：只要以 `${` 开头即执行 `substring(2, value.length() - 1)`，不校验是否以 `}`
   结尾——非法表达式（如 `"${order.timeout"`）会被静默截去最后一个字符；仅以首个 `:` 分割默认值，无法表达包含 `:` 且需转义的默认值；
   `@EnvValue` 的 Javadoc 写明使用 `${...}` 语法，但实现同样接受纯键名（无校验）。

10. **setter 注入扫描全部公开方法**：`inject(Object)` 遍历 `ReflectResolver.getMethods(clazz)` 的所有公开方法（含从
    `Object` 继承的 `wait(long)` 等），逐一执行参数注解解析；对每个方法都做完整注解反射，存在无谓开销；且「setter
    注入」实际只认参数上的注解，方法本身不支持 `@CtxInject`（注解 `@Target` 不含 `METHOD`）。

11. **注解元信息不完整**：`@CtxInject`/`@CtxQualifier` 未标注 `@Documented`（仅 `@EnvValue` 标注），`@Target` 仅覆盖
    `PARAMETER`/`FIELD`，不支持 `METHOD`（setter 方法）/`CONSTRUCTOR`/`TYPE`；与 Spring 的 `@Autowired` 语义相比不支持
    `required=false` 之外的细粒度控制（`@Primary`/`@Order` 等）。

12. **依赖声明与 JDK 兼容性**：POM 显式声明 `i2f-convert` 但源码无直接 import（经 `RichConverter` 间接使用），属可清理的冗余声明；
    `Injector` 直接使用 `javax.annotation.Resource`/`PostConstruct`/`PreDestroy`，在 JDK8 由内置 `javax.annotation`
    提供，JDK11+ 运行时需额外引入 `javax.annotation-api`。

13. **无单元测试**：模块无 `src/test`，构造器/setter/字段/参数/生命周期五类注入路径及 `@EnvValue` 复杂绑定均未受回归保护。
