# i2f-environment-impl 环境配置实现层

> 环境配置契约的默认实现层——`SystemAdditionalEnvironment` 以**单例 + 静态快照 + 实例可写层 + 系统属性/环境变量 +
SPI/JSON 环境**多来源链路聚合 JVM 运行时信息、启动参数、类路径属性文件与扩展环境；`ListableDelegateEnvironment` 以
`CopyOnWriteArrayList` 委托链对多个 `IEnvironment` 做优先级聚合（首个非空胜出）；`ObjectEnvironment` 把任意对象或宽松 JSON
> 树适配为按点路径取值的环境，配合 `IEnvironmentProvider` SPI 接入；`Binder` 提供从环境属性到 POJO/Map/List/基元的多风格键名回退绑定管线。被
`i2f-jdbc-procedure` 默认装配为执行器环境，并被 `i2f-injector` 用于属性注入。

---

## 模块定位

| 维度     | 说明                                                                                                                                                                           |
|--------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **功能** | `IEnvironment`/`IWritableEnvironment` 的默认实现：JVM 运行时信息采集 + 多来源环境查找 + 委托链聚合 + 对象/JSON 环境 + 属性绑定器                                                                               |
| **层级** | i2f-jdk 基础工具层（`impl` 实现层，对应 `i2f-environment-std` 契约）                                                                                                                        |
| **设计** | 单例 + 静态快照 + 多来源查找链 + SPI；委托链 + 首个非空胜出；对象路由环境；策略分派式 Binder                                                                                                                    |
| **规模** | 2 个子包 5 源文件、约 890 行（`impl` 4 类：`SystemAdditionalEnvironment` 297、`ObjectEnvironment` 101、`ListableDelegateEnvironment` 44、`IEnvironmentProvider` 14；`bind` 1 类：`Binder` 435） |
| **入口** | `SystemAdditionalEnvironment.INSTANCE`、`new ListableDelegateEnvironment()`、`ObjectEnvironment.from/fromJson`、`Binder.bindOf`                                                 |

典型场景：执行引擎或注入器需要读取 JVM 运行时信息（PID、classpath、启动参数、操作系统版本等）、从系统属性/环境变量/类路径
`env.properties`/宽松 JSON 配置中读取配置，或把以点分路径组织的配置批量绑定为强类型对象时，通过 `IEnvironment` 统一门面与
`Binder` 完成访问与绑定。

---

## 模块路径

`i2f-jdk/i2f-environment-impl`（artifactId `i2f-environment-impl`，groupId 继承 `i2f.turbo`，版本 `1.0-jdk8`）。

包结构为 `i2f.environment.impl`（环境实现与 SPI）与 `i2f.environment.bind`（`Binder` 绑定器）。

---

## 模块依赖

| 依赖                                               | 类型                                         | 使用情况           | 说明                                                                                      |
|--------------------------------------------------|--------------------------------------------|----------------|-----------------------------------------------------------------------------------------|
| `org.projectlombok:lombok`                       | 编译期注解处理                                    | **真实使用**       | `ObjectEnvironment` 上的 `@Data`/`@NoArgsConstructor`                                     |
| `i2f.turbo:i2f-environment-std`                  | 编译+运行期                                     | **真实使用**       | 实现 `IEnvironment`/`IWritableEnvironment` 契约                                             |
| `i2f.turbo:i2f-jvm`                              | 编译+运行期                                     | **真实使用**       | `JvmUtil.getPid()` 采集进程 PID                                                             |
| `i2f.turbo:i2f-reflect`                          | 编译+运行期                                     | **真实使用**       | `ObjectRouteResolver`/`Visitor`（对象路由）、`ReflectResolver`/`RichConverter`（Binder 反射与类型转换） |
| `i2f.turbo:i2f-text`                             | 编译+运行期                                     | **真实使用**       | `StringUtils` 的 `toSnake/toCamel/toUnderScore/toPascal/toLower/toUpper` 风格映射            |
| `i2f.turbo:i2f-io-stream`                        | 编译+运行期                                     | **真实使用**       | `StreamUtil.readString(reader, true)` 读取 JSON 字符流并关闭                                    |
| `i2f.turbo:i2f-serialize-impl`                   | 编译+运行期                                     | **真实使用**       | `Json2Serializer` 解析宽松 JSON（支持注释、无引号键、单双引号、末尾逗号）                                        |
| `i2f.turbo:i2f-convert` / `i2f.turbo:i2f-typeof` | 传递依赖（经 `i2f-reflect`/`i2f-serialize-impl`） | **真实使用但未直接声明** | `Binder` 直接 import `ObjectConvertor`、`TypeOf`、`TypeToken`，POM 未显式声明（隐性依赖）               |
| `maven-assembly-plugin`                          | 构建插件                                       | fat-jar 打包     | 与同层模块一致的打包方式                                                                            |

---

## 架构

### 类结构

| 类                                | 行数  | 实现/继承                                                    | 职责                                                                                                                                                                                                                                        |
|----------------------------------|-----|----------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `SystemAdditionalEnvironment`    | 297 | `implements IWritableEnvironment`                        | 单例 `INSTANCE`；静态块采集 15 项 JVM/编译/OS 信息、`-D`/`--` 启动参数、`env.path` 指定的类路径 properties，并装配 `ServiceLoader<IEnvironmentProvider>` SPI 与同名 `.jsonc`/`.json` 的 `ObjectEnvironment`；`getProperty` 多来源查找、`setProperty` 双写删除、`getPropertyNames` 汇总键名 |
| `ListableDelegateEnvironment`    | 44  | `implements IEnvironment`                                | 持有 `CopyOnWriteArrayList<IEnvironment>` 委托链（默认装入 `SystemAdditionalEnvironment.INSTANCE`）；`getProperty` 首个非 null 胜出、`getPropertyNames` 反向遍历并集合并                                                                                            |
| `ObjectEnvironment`              | 101 | `implements IEnvironment`                                | 把任意 `target` 对象（含宽松 JSON 解析出的 Map/List 树）适配为环境：`getProperty` 经 `Visitor.visit(name, target)` 按点路径取值并字符串化；`getPropertyNames`/`getAllProperties` 经 `ObjectRouteResolver.toRouteMap(target)` 展开路由键；支持 `prefix` 包装/剥离                         |
| `IEnvironmentProvider`           | 14  | `extends Supplier<IEnvironment>`（`@FunctionalInterface`） | SPI 扩展点，`ServiceLoader` 加载后调用 `get()` 获得环境，非 null 则加入静态环境链                                                                                                                                                                                |
| `Binder`（`i2f.environment.bind`） | 435 | 无（工具类）                                                   | 环境属性绑定器：前缀平铺提取、对象树构建、多风格键名回退查找、基础/日期/Map/Iterable/数组/POJO 递归绑定                                                                                                                                                                            |

### 架构图

```mermaid
flowchart TD
    subgraph std["i2f-environment-std 契约层"]
        IE["IEnvironment\n───────────\ngetProperty(name)\ngetPropertyNames()\n+ getInteger/getLong/getBoolean/getDouble"]
        IWE["IWritableEnvironment\n───────────\nsetProperty(name,value)\n+ setInteger/setLong/setBoolean/setDouble"]
        IWE -->|extends| IE
    end

    subgraph impl["i2f-environment-impl 实现层"]
        SYS["SystemAdditionalEnvironment\n(IWritableEnvironment)\n单例 INSTANCE"]
        LDE["ListableDelegateEnvironment\n(IEnvironment)\nCopyOnWriteArrayList 委托链"]
        OE["ObjectEnvironment\n(IEnvironment)\n对象/JSON 点路径环境"]
        SPIE["IEnvironmentProvider\n(SPI)\nSupplier<IEnvironment>"]
        BIND["Binder\n(bind 子包)\n属性→对象绑定"]
    end

    subgraph src["SystemAdditionalEnvironment 多来源存储与查找顺序"]
        M["map\nConcurrentHashMap\nsetProperty 实例可写层"]
        SP["System.getProperty\n系统属性(-D)"]
        SE["System.getenv\n环境变量"]
        U["unmodifiedMap\n静态快照(不可修改)\n15 项运行时 + 启动参数 + env 文件属性"]
        UE["unmodifiedMapEnv\n静态环境列表(不可修改)\nSPI 环境 + JSON 环境"]
        ENV["环境变量名规整回退\n1) 去 - 且 .→_ 转大写\n2) - 与 . 均→_ 转大写"]
    end

    IWE -.->|实现| SYS
    IE -.->|实现| LDE
    IE -.->|实现| OE
    SPIE -.->|ServiceLoader| SYS
    SYS_REF["SystemAdditionalEnvironment.INSTANCE"] -->|默认首元素| LDE

    SYS --> M
    SYS --> U
    SYS --> UE
    M --> SP --> SE --> U --> UE --> ENV

    LDE -->|getProperty\n首个非 null 胜出| SYS
    SYS -.->|setProperty 写穿| SP
    BIND -->|getProperty/getPropertyNames| IE
    OE -.->|getEnvJsonFile 装配| UE
```

### 控制流一览

| 场景     | 组件                                             | 流程                                                                                                                                                                                                           |
|--------|------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 读取属性   | `SystemAdditionalEnvironment.getProperty`      | `name==null` 返回 null；依次查实例 `map` → `System.getProperty` → `System.getenv(name)` → `unmodifiedMap` → `unmodifiedMapEnv` 逐个 → 规整环境变量变体 1 → 变体 2；任一来源返回非空值即返回；全过程记录 `hasEmptyValue`，均无值但有显式空值时返回 `""`，否则 `null` |
| 写入附加属性 | `SystemAdditionalEnvironment.setProperty`      | `name==null` 直接返回；`value!=null` 时 `map.put` + `System.setProperty`（双写、全局副作用）；`value==null` 时 `map.remove(name)`（仅删除实例层）                                                                                      |
| 键名枚举   | `SystemAdditionalEnvironment.getPropertyNames` | `LinkedHashSet` 合并 `map` 键、`unmodifiedMap` 键、`unmodifiedMapEnv` 各环境键名、`System.getenv()` 全部键、`System.getProperties()` 全部键名                                                                                    |
| 委托链读取  | `ListableDelegateEnvironment.getProperty`      | 正向遍历 `list`，`env.getProperty(name)` 首个非 `null` 即返回（空字符串也视为命中）                                                                                                                                                |
| 委托链枚举  | `ListableDelegateEnvironment.getPropertyNames` | 反向遍历 `list`（索引 0 最后加入 `LinkedHashSet`），返回并集列表                                                                                                                                                                |
| 对象环境读取 | `ObjectEnvironment.getProperty`                | 按 `prefix` 剥离前缀 → `Visitor.visit(name, target).get()` → 非 null 转 `String.valueOf`，任意异常返回 null                                                                                                                |
| 对象环境枚举 | `ObjectEnvironment.getPropertyNames`           | `ObjectRouteResolver.toRouteMap(target).keySet()` 转 `ArrayList`                                                                                                                                              |
| 环境装载   | `SystemAdditionalEnvironment` 静态块              | 采集运行时信息 → 解析启动参数 → 读取 `env.path` 指定的 properties → `ServiceLoader` 加载 SPI 环境 → 读取同名 `.jsonc`/`.json` 构造 `ObjectEnvironment` → 两个静态字段包装为不可修改集合                                                                 |
| 配置绑定   | `Binder.bind` / `bindOf`                       | 按目标类型分派：基元/日期直接取属性转换；Object/Map 按前缀平铺转对象树；Iterable/数组回退一级前缀过滤提取；POJO 实例化后按字段递归绑定（默认最大深度 20 层）                                                                                                                |

---

## 核心类详解

### SystemAdditionalEnvironment — 多来源 JVM 信息单例环境

```java
public class SystemAdditionalEnvironment implements IWritableEnvironment {
    public static final SystemAdditionalEnvironment INSTANCE = new SystemAdditionalEnvironment();
    // 15 个 public static final 运行时属性名常量
    protected static final Map<String, String> unmodifiedMap;      // 不可修改静态快照
    protected static final List<IEnvironment> unmodifiedMapEnv;    // 不可修改静态环境列表
    protected ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>(); // 实例可写层
}
```

#### 采集的 15 项运行时信息（静态块一次性快照）

| 属性名常量                                   | 值来源                                              | 说明                                    |
|-----------------------------------------|--------------------------------------------------|---------------------------------------|
| `runtime.boot.class.path`               | `RuntimeMXBean.getBootClassPath()`               | **try-catch 空吞**（JDK 9+ 移除该方法，抛异常则缺失） |
| `runtime.class.path`                    | `RuntimeMXBean.getClassPath()`                   | 应用 classpath                          |
| `runtime.input.arguments`               | `RuntimeMXBean.getInputArguments()`              | 启动参数，`StringJoiner("\n")` 换行拼接        |
| `runtime.library.path`                  | `RuntimeMXBean.getLibraryPath()`                 | 本地库路径                                 |
| `runtime.pid`                           | `JvmUtil.getPid()`                               | 进程 PID（i2f-jvm 提供）                    |
| `runtime.start.time`                    | `RuntimeMXBean.getStartTime()`                   | JVM 启动时间戳                             |
| `runtime.vm.name`                       | `RuntimeMXBean.getVmName()`                      | VM 名称                                 |
| `runtime.vm.vendor`                     | `RuntimeMXBean.getVmVendor()`                    | VM 厂商                                 |
| `runtime.vm.version`                    | `RuntimeMXBean.getVmVersion()`                   | VM 版本                                 |
| `compilation.total.compilation.time`    | `CompilationMXBean.getTotalCompilationTime()`    | **快照值永不更新**（动态指标被冻结）                  |
| `compilation.name`                      | `CompilationMXBean.getName()`                    | 即时编译器名称                               |
| `operating.system.arch`                 | `OperatingSystemMXBean.getArch()`                | 系统架构                                  |
| `operating.system.available.processors` | `OperatingSystemMXBean.getAvailableProcessors()` | CPU 核心数                               |
| `operating.system.version`              | `OperatingSystemMXBean.getVersion()`             | 系统版本                                  |
| `operating.system.name`                 | `OperatingSystemMXBean.getName()`                | 系统名称                                  |

#### 静态块装载的附加来源

1. **启动参数属性**：`getInputArgumentsProperties()` 遍历 `RuntimeMXBean.getInputArguments()`，去掉 `-D` 或 `--` 前缀后按
   `=` 拆分为键值（`arr[0].trim()` → `arr[1].trim()`），写入静态 `map`。
2. **环境属性文件**：`envName` 取值顺序为 `System.getProperty("env.path")` → 启动参数中的 `env.path` → 默认
   `"env.properties"`；`getEnvFileProperties(envName)` 通过线程上下文类加载器（回退本类加载器）读取**类路径资源**
   `properties.load(is)`，结果合并进静态 `map`。
3. **SPI 扩展环境**：`ServiceLoader.load(IEnvironmentProvider.class)` 遍历提供者，`provider.get()` 返回非 null 则按服务发现顺序加入
   `envList`。
4. **JSON 环境**：`getEnvJsonFile(envName)` 将 `envName` 取最后一个 `.` 之前部分作为基名，按 `.jsonc` → `.json`
   顺序查找类路径资源，命中即经 `ObjectEnvironment.fromJson(Reader)`（宽松 JSON）构造环境并追加到 `envList`。
5. 最后 `unmodifiedMap = Collections.unmodifiableMap(map)`、`unmodifiedMapEnv = Collections.unmodifiableList(envList)`。

#### getProperty 多来源查找链

```mermaid
flowchart LR
    Q["getProperty(name)"] --> N{"name == null?"}
    N -->|是| RN["返回 null"]
    N -->|否| M{"实例 map\n非空值?"}
    M -->|是| RM["返回实例可写值"]
    M -->|否| SP{"System.getProperty\n非空值?"}
    SP -->|是| RSP["返回系统属性"]
    SP -->|否| SE{"System.getenv(name)\n非空值?"}
    SE -->|是| RSE["返回环境变量"]
    SE -->|否| U{"unmodifiedMap\n非空值?"}
    U -->|是| RU["返回快照值(运行时/启动参数/env文件)"]
    U -->|否| UE{"unmodifiedMapEnv\n逐个非空值?"}
    UE -->|是| RUE["返回 SPI 或 JSON 环境值"]
    UE -->|否| E1{"规整变体1或2\nSystem.getenv 非空值?"}
    E1 -->|是| RE["返回规整环境变量值"]
    E1 -->|否| EMP{"hasEmptyValue?"}
    EMP -->|是| RE0["返回 空字符串"]
    EMP -->|否| RN2["返回 null"]
```

**语义要点**：

- **非空值优先**：所有来源都以 `ret != null && !ret.isEmpty()` 判定命中；遇到空字符串会继续向后查找，同时把 `hasEmptyValue`
  置为 true。
- **空值回退**：若全部来源都无有效非空值，但任一来源返回过 `""`，最终返回 `""` 而非 `null`——调用方的默认值逻辑（如
  `IEnvironment.getProperty(name, defVal)` 仅判断 `null`）不会触发。
- **环境变量名规整**：变体 1 将属性名中的 `-` 删除、`.` 替换为 `_` 后转大写；变体 2 将 `-` 与 `.` 都替换为 `_` 后转大写，以适配
  `APP_DATASOURCE_URL` 之类的环境变量命名。
- **优先级特征**：`System.getProperty`（含 `-D` 参数）高于 `unmodifiedMap`（含 `--` 启动参数与 env 属性文件），因此同名键会以
  JVM 系统属性为准。

#### setProperty 双写与删除行为

```java
@Override
public void setProperty(String name, String value) {
    if (name == null) {
        return;                            // 静默忽略
    }
    if (value != null) {
        map.put(name, value);              // 本地可写层
        System.setProperty(name, value);   // 写穿全局 JVM 系统属性（副作用）
    } else {
        map.remove(name);                  // 仅删除实例可写层，不影响 System 属性/静态快照
    }
}
```

**设计含义**：`setProperty` 将附加属性同时暴露给整个 JVM 进程（任意代码 `System.getProperty` 可见），这是有意的"
附加系统环境"语义——但对宿主进程存在全局污染风险；`value == null` 仅从实例层删除，若 `System` 属性或静态快照中存在同名键，
`getProperty` 仍会命中后续来源。

#### getPropertyNames 汇总行为

```java
@Override
public List<String> getPropertyNames() {
    Set<String> ret = new LinkedHashSet<>();
    ret.addAll(map.keySet());
    ret.addAll(unmodifiedMap.keySet());
    for (IEnvironment env : unmodifiedMapEnv) {
        ret.addAll(env.getPropertyNames());
    }
    ret.addAll(System.getenv().keySet());
    ret.addAll(System.getProperties().stringPropertyNames());
    return new ArrayList<>(ret);
}
```

返回集合包含**进程全部环境变量**与**全部系统属性**，在部署环境中通常是数百至数千个键；`Binder.extractPrefixFlatMap`
会遍历该列表，因此高规模枚举场景需关注性能。

### ListableDelegateEnvironment — 委托链环境

```java
public class ListableDelegateEnvironment implements IEnvironment {
    protected CopyOnWriteArrayList<IEnvironment> list = new CopyOnWriteArrayList<>();

    {
        list.add(SystemAdditionalEnvironment.INSTANCE);  // 默认首个元素
    }

    @Override
    public String getProperty(String name) {
        for (IEnvironment env : list) {
            String prop = env.getProperty(name);
            if (prop != null) {
                return prop;   // 首个非 null 胜出（空串也会直接返回）
            }
        }
        return null;
    }

    @Override
    public List<String> getPropertyNames() {
        Set<String> ret = new LinkedHashSet<>();
        ArrayList<IEnvironment> arr = new ArrayList<>(list);
        for (int i = arr.size() - 1; i >= 0; i--) {
            ret.addAll(arr.get(i).getPropertyNames());
        }
        return new ArrayList<>(ret);
    }
}
```

- **空串胜出语义**：`getProperty` 只判断 `prop != null`，因此排在链首的 `SystemAdditionalEnvironment` 对"存在但为空"的属性返回
  `""` 时会直接返回 `""`，不会继续查找后续委托环境（与 `SystemAdditionalEnvironment` 内部跳过空值的逻辑不同）。
- **扩展性约束**：`list` 为 `protected` 字段且类中**未提供任何公开的 add/remove 方法**
  ——包外使用者既不能追加自定义环境层，也不能移除默认层，委托链能力事实上无法被外部使用（除非继承该类并在子类中直接操作
  `list`）。
- **枚举顺序**：`getPropertyNames` 反向遍历加入 `LinkedHashSet`，索引 0（默认 `SystemAdditionalEnvironment.INSTANCE`
  ）的键名最后加入；仅影响列表顺序，不影响单键查找优先级。

### ObjectEnvironment — 对象/JSON 环境

```java
@Data
@NoArgsConstructor
public class ObjectEnvironment implements IEnvironment {
    protected String prefix;
    protected Object target;

    public static ObjectEnvironment from(Object target) { ... }
    public static ObjectEnvironment from(String prefix, Object target) { ... }
    public static ObjectEnvironment fromJson(String json) { ... }
    public static ObjectEnvironment fromJson(Reader reader) throws IOException { ... }
    public static ObjectEnvironment fromJson(File file) throws IOException { ... }

    @Override
    public String getProperty(String name) {
        try {
            name = unwarpPrefix(name);                  // 若以 prefix. 开头则剥离
            Visitor visitor = Visitor.visit(name, target);
            Object val = visitor.get();
            return val == null ? null : String.valueOf(val);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public List<String> getPropertyNames() {
        Map<String, Object> routeMap = ObjectRouteResolver.toRouteMap(target);
        return new ArrayList<>(routeMap.keySet());
    }

    public Map<String, Object> getAllProperties() {      // 便捷方法，非契约方法
        return ObjectRouteResolver.toRouteMap(target);
    }
}
```

- **取值方式**：`getProperty` 以 `Visitor.visit(name, target)` 按点分路径反射/路由访问对象（支持嵌套字段/Map/List
  下标路径），命中值非 null 时 `String.valueOf` 返回，任意异常（路径不存在、类型不匹配等）静默返回 `null`。
- **枚举方式**：`getPropertyNames` 与 `getAllProperties` 使用 `ObjectRouteResolver.toRouteMap(target)` 把对象展开为
  `路由键 → 值` 的 Map；键名是**未加 prefix 的对象内部点路径**。
- **JSON 解析**：`fromJson` 使用 `Json2Serializer` 的宽松解析（支持注释、键名不加引号、单引号/双引号字符串、末尾逗号），解析结果为
  Map/List 树后包装为 `ObjectEnvironment`。
- **前缀语义**：`getProperty` 在 `name` 以 `prefix + "."` 开头时剥离前缀再访问目标；`wrapPrefix` 方法预留但未参与
  `getPropertyNames` 输出（见瑕疵）。

### IEnvironmentProvider — 环境扩展 SPI

```java
@FunctionalInterface
public interface IEnvironmentProvider extends Supplier<IEnvironment> {
}
```

- 扩展方实现该接口并在 `META-INF/services/i2f.environment.impl.IEnvironmentProvider` 登记实现类全限定名；
  `SystemAdditionalEnvironment` 静态块在首次类加载时通过 `ServiceLoader` 实例化并调用 `get()`。
- 提供者返回 `null` 会被跳过；返回的环境按服务发现顺序位于 JSON 环境之前（`unmodifiedMapEnv` 中 SPI 在前、JSON 在后）。

### Binder — 环境属性绑定器

`Binder` 提供"从 `IEnvironment` 按前缀/键名绑定为 Java 对象"的完整管线，默认最大递归深度 20 层。

#### 公共 API

| 方法                                                                           | 说明                                                                                       |
|------------------------------------------------------------------------------|------------------------------------------------------------------------------------------|
| `<T> T Binder.bindOf(String prefix, Class<T> clazz, IEnvironment env)`       | 静态入口，新建 Binder 并绑定为 `clazz` 实例                                                           |
| `<T> T Binder.bindOf(String prefix, TypeToken<T> token, IEnvironment env)`   | 静态入口，带泛型 `TypeToken` 的绑定                                                                 |
| `Object Binder.bindOf(String prefix, Type type, IEnvironment env)`           | 静态入口，任意反射 `Type` 绑定                                                                      |
| `Object bind(String prefix, Type type, IEnvironment env)`                    | 实例入口，等价于 `bind(prefix, type, null, 20, env)`                                             |
| `Map<String, String> extractPrefixFlatMap(String prefix, IEnvironment env)`  | 遍历 `env.getPropertyNames()`，按规范化前缀匹配，剥离前缀后以剩余子路径为键平铺返回；值经 `getProperty(name, env)` 多风格查找 |
| `Object extractPrefixObject(String prefix, IEnvironment env)`                | `extractPrefixFlatMap` + `convertAsObjectTree` 生成嵌套 Map/List 对象树                         |
| `String getProperty(String name, IEnvironment env)`                          | 多风格键名回退查找（见下）；只要任一尝试命中过 `""` 则最终返回 `""`，否则 `null`                                        |
| `Object convertAsObjectTree(Map<String, String> flatMap)`                    | 将点分键与 `name[idx]` 下标键还原为嵌套 Map/List 树                                                    |
| `String normalizeProperty(String str)`                                       | 对点分各段执行 `toSnake` 规范化（保留 `[...]` 后缀）                                                     |
| `String partMapperProperty(String str, Function<String, String> partMapper)` | 对点分各段应用风格函数，保留末尾 `[...]` 后缀                                                              |

#### getProperty 多风格键名回退

按以下顺序逐一尝试 `env.getProperty(...)`，命中**非空值**立即返回：

1. 原始键名（原样）
2. `normalizeProperty(name)`（各段 `toSnake`）
3. 各段 `toCamel`
4. 各段 `toUnderScore`
5. 环境变量风格 1：各段 `toUnderScore` 后把 `.`、`[`、`]` 替换为 `_` 并转大写
6. 环境变量风格 2：各段 `toPascal` 后同样替换并转大写
7. **暴力笛卡尔搜索**：将键名按 `.` 拆段，对每段在 6 种风格（`toSnake`/`toCamel`/`toUnderScore`/`toPascal`/`toLower`/
   `toUpper`）中做全组合枚举，逐组合拼回点分键名查询，直到命中或遍历完（复杂度 `6^n`，`n` 为段数）

全过程记录 `hasEmptyValue`：若所有尝试都未得到非空值但曾返回 `""`，返回 `""`；否则返回 `null`。

#### bind 类型分派管线

```mermaid
flowchart TD
    B["bind(prefix, type, relTypes, level, env)"] --> L{"level < 0?"}
    L -->|是| NUL["返回 null"]
    L -->|否| RT["clazz = TypeToken.rawType(type)"]
    RT --> BASE{"基础类型 / BigDecimal 兼容 / 日期类型?"}
    BASE -->|是| B1["getProperty(prefix, env)\nObjectConvertor.tryConvertAsType"]
    BASE -->|否| OBJ{"type == Object.class?"}
    OBJ -->|是| O1["extractPrefixFlatMap(prefix)\n为空→getProperty(prefix) 原值\n否则→convertAsObjectTree"]
    OBJ -->|否| MAP{"Map 类型?"}
    MAP -->|是| M1["extractPrefixFlatMap(prefix)\n→ convertAsObjectTree\n→ RichConverter.convert2Type"]
    MAP -->|否| ITR{"Iterable 或数组?"}
    ITR -->|是| I1["回退上一级 prefix\n过滤 lsuffix 前缀键\n→ 对象树取 lsuffix 节点\n→ RichConverter.convert2Type"]
    ITR -->|否| POJO["ReflectResolver.getInstance(clazz)\nlevel-1 < 0 → 返回空实例"]
    POJO --> F["遍历字段：解析 TypeVariable 实参\n递归 bind(prefix+'.'+field, genericType, level-1)\nval!=null 或 oldVal==null 时回填字段"]
```

- **基础/日期**：单值绑定，`ObjectConvertor.tryConvertAsType(val, clazz)`。
- **Map/Object**：依赖 `getPropertyNames()` 枚举前缀下所有键构建对象树；`Object` 目标在无前缀子属性时退化为单值。
- **Iterable/数组**：回退到上一级 prefix（`prefix.lastIndexOf(".")` 截断），按 `lsuffix` 过滤平铺键后构树，取出
  `rawMap.get(lsuffix)` 再交 `RichConverter.convert2Type` 转成目标集合/数组。
- **POJO**：反射实例化后逐字段递归绑定，支持泛型字段 `TypeVariable` 按父级 `ParameterizedType` 实参替换；字段级异常仅
  `printStackTrace` 后继续其他字段。
- **类型转换**：`RichConverter`（i2f-reflect）负责集合/嵌套结构到目标泛型类型的转换。

#### 使用示例

```java
// 1) 默认读取：委托链仅含 SystemAdditionalEnvironment.INSTANCE
IEnvironment env = new ListableDelegateEnvironment();
String pid = env.getProperty(SystemAdditionalEnvironment.RUNTIME_PID);
int processors = env.getInteger(SystemAdditionalEnvironment.OPERATING_SYSTEM_AVAILABLE_PROCESSORS);

// 2) 通过单例写入附加属性（同时写穿 System.setProperty）
SystemAdditionalEnvironment.INSTANCE.setProperty("app.mode", "prod");

// 3) 将对象/JSON 适配为环境
ObjectEnvironment jsonEnv = ObjectEnvironment.fromJson("{ app:{ name:'demo', timeout:30 } }");
String name = jsonEnv.getProperty("app.name");     // demo
List<String> names = jsonEnv.getPropertyNames();  // [app.name, app.timeout]

// 4) 按前缀绑定为 POJO（支持 kebab/snake/camel/环境变量风格键名回退）
//    环境键：app.datasource.url / app.datasource.max-active / app.datasource.slaves[0].url ...
DataSourceProps props = Binder.bindOf("app.datasource", DataSourceProps.class, env);

// 5) 绑定为 Map 或 List
Map<String, Object> tree = (Map<String, Object>) Binder.bindOf("app.datasource", Map.class, env);
List<String> hosts = (List<String>) Binder.bindOf("app.servers", List.class, env);
```

---

## 依赖与消费关系

### 消费关系图

```mermaid
flowchart LR
    subgraph impl["i2f-environment-impl"]
        SYS["SystemAdditionalEnvironment"]
        LDE["ListableDelegateEnvironment"]
        OE["ObjectEnvironment"]
        SPIE["IEnvironmentProvider"]
        BIND["Binder"]
    end

    STD["i2f-environment-std"] -->|契约| impl
    JVM["i2f-jvm\nJvmUtil"] -->|getPid| SYS
    REFLECT["i2f-reflect\ni2f-text\ni2f-io-stream\ni2f-serialize-impl"] -->|工具依赖| impl

    LDE -->|environment 字段\n默认装配| EXE["i2f-jdbc-procedure\nBasicJdbcProcedureExecutor"]
    BIND -->|属性注入/参数注入| INJ["i2f-injector\nInjector"]
    INJ -.->|继承| SPRINJ["i2f-spring-core\nSpringInjector"]
    LDE -.->|代码生成文本\n(字符串常量)| IDEA["i2f-tools/\ni2f-jdbc-procedure-idea-plugin"]
    SYS -.->|直接实例化| TEST["i2f-tools/i2f-tools-hitl-test\nTestAgent"]
    impl -->|聚合| ALL["i2f-jdk-all"]
```

### 消费者清单

| 消费方                                             | 层级         | 引用方式                         | 说明                                                                                            |
|-------------------------------------------------|------------|------------------------------|-----------------------------------------------------------------------------------------------|
| `i2f-jdbc-procedure.BasicJdbcProcedureExecutor` | i2f-jdk    | `import` + 字段默认值             | `protected volatile IEnvironment environment = new ListableDelegateEnvironment();`，并支持构造器注入替换 |
| `i2f-injector.Injector`                         | i2f-jdk    | POM compile + `new Binder()` | `@EnvValue` 字段/参数绑定、`@PostConstruct`/`@PreDestroy` 有参注入均经 `Binder`                            |
| `i2f-spring-core.SpringInjector`                | i2f-spring | 传递依赖 + 继承 `Injector`         | 复用 `Binder` 解析 `@Value`/`@EnvValue`                                                           |
| `i2f-jdbc-procedure-idea-plugin`                | i2f-tools  | 字符串常量（代码生成文本）                | 生成 `"import i2f.environment.impl.ListableDelegateEnvironment;\n"` 文本，非编译期依赖                   |
| `i2f-tools-hitl-test.TestAgent`                 | i2f-tools  | 直接实例化                        | `new SystemAdditionalEnvironment()` 作为测试环境                                                    |
| `i2f-jdk-all`                                   | 聚合         | 依赖声明                         | 全仓聚合门面                                                                                        |

---

## 与相邻模块对比

| 模块                                     | 定位              | 对比                                                            |
|----------------------------------------|-----------------|---------------------------------------------------------------|
| `i2f-environment-std`                  | 契约层（2 接口）       | 本模块是其实现层；std 只定义方法签名，impl 提供多来源环境、委托链、对象环境与绑定器                |
| `i2f-injector`                         | 通用注入器           | 面向 `IContext` 与 `IEnvironment` 做 Bean/属性注入，属性绑定依赖本模块 `Binder` |
| `i2f-context-std` / `i2f-context-impl` | 命名上下文（对象存取）     | 同为 std/impl 分层；context 存任意对象、environment 存 String 键值          |
| `i2f-properties`                       | Properties 文件读写 | 侧重配置文件解析；environment 侧重多来源环境聚合与系统属性桥接                         |
| `System.getProperty` 直接调用              | JDK 原生          | environment 在其上叠加静态快照、SPI/JSON 环境、委托链与类型绑定能力                  |

---

## 已知缺陷与设计约束

1. **[高危] `getEnvJsonFile` 对无扩展名 `env.path` 越界崩溃**：
   `int idx = envName.lastIndexOf("."); String name = envName.substring(0, idx);` 当 `envName` 不含 `.`（例如
   `-Denv.path=env`）时 `idx == -1`，`substring(0, -1)` 抛 `StringIndexOutOfBoundsException`，发生在类静态初始化阶段导致
   `ExceptionInInitializerError`，整个环境类不可用。

2. **[NPE 风险] MXBean 可空未防护**：`CompilationMXBean`（无 JIT 的 JVM）与 `OperatingSystemMXBean` 在部分运行环境下可能为
   null，静态块中直接调用其方法会导致 `ExceptionInInitializerError` 使类加载失败；仅 `getBootClassPath()` 一处有 try-catch
   保护。

3. **[异常吞噬] 静态块与加载过程空 catch/printStackTrace**：`getBootClassPath()` 的 `catch (Exception e) {}` 静默吞掉 JDK
   9+ 的 `UnsupportedOperationException`；`getEnvFileProperties`/`getEnvJsonFile` 仅打印堆栈（`e.printStackTrace()`
   ）不抛出，配置加载失败无告警；`getEnvJsonFile` 只捕获 `IOException`，宽松 JSON 解析异常会直接中断静态初始化。

4. **[死代码] 静态块与工具方法中的不可达分支**：静态块 `String envName = null;` 后判断 `envName.isEmpty()` 永假；
   `getInputArgumentsProperties` 在 `if (!argument.contains("=")) continue;` 之后 `split("=", 2)` 必为长度 2，
   `arr.length == 1` 分支不可达；`getEnvFileProperties` 与 `getEnvJsonFile` 对空 `Properties` 的判空检查冗余。

5. **[快照冻结] 动态指标不更新**：`compilation.total.compilation.time` 等本应动态变化的 MXBean 指标在类加载时采集一次后永久冻结，读取值具有误导性。

6. **[优先级特征] 静态快照低于系统属性/环境变量**：`unmodifiedMap`（含 `--` 启动参数与 env 属性文件）排在
   `System.getProperty`、`System.getenv` 之后，同名键会被系统属性/环境变量遮蔽；`setProperty("runtime.pid", ...)` 也因
   `System.getProperty` 优先级更高而无法覆盖 `-D` 属性或环境变量。

7. **[全局副作用] setProperty 写穿 System 属性**：`setProperty` 调用 `System.setProperty`，将应用级附加属性泄漏到整个 JVM
   进程，可能与其他库的系统属性约定冲突；且该行为**不可关闭**。

8. **[删除语义受限] value == null 仅删实例层**：`setProperty(name, null)` 仅 `map.remove(name)`，不清理 `System` 属性、静态快照或
   SPI/JSON 环境；同名键若存在于其他来源，`getProperty` 仍会返回后续来源值；契约中无其他删除 API。

9. **[语义差异] 空字符串处理不一致**：`SystemAdditionalEnvironment.getProperty` 跳过空字符串并在所有来源都无有效值时返回
   `""`；`ListableDelegateEnvironment.getProperty` 却以 `prop != null` 判命中，链首返回 `""` 会遮蔽后续委托环境；
   `Binder.getProperty` 亦以 `""` 表示"存在但为空"；`IEnvironment.getProperty(name, defVal)` 仅在 null
   时回退默认值，导致空值属性无法使用默认值。

10. **[性能] getPropertyNames 返回全量系统键**：`SystemAdditionalEnvironment.getPropertyNames` 每次调用都新建集合并合并
    `System.getenv()` 与 `System.getProperties()` 全量键名，规模可达数千；`Binder.extractPrefixFlatMap` 会对每个键调用
    `normalizeProperty` 与 `getProperty`，高频绑定开销显著。

11. **[暴力搜索复杂度] Binder 笛卡尔组合**：`Binder.getProperty` 在固定风格未命中后，对点分段做 6 种风格的 `6^n`
    组合枚举；段数较多（如 5 段为 7776 次）且环境实现每次查找都可能扫描多来源，性能急剧下降。键名风格应尽量以规范形式登记，作为最后兜底。

12. **[扩展性缺陷] 委托链无法外部操作**：`ListableDelegateEnvironment.list` 为 `protected` 且无公开 add/remove
    方法——包外使用者无法追加自定义 `IEnvironment` 层，`ListableDelegateEnvironment` 实际上退化为"只能含
    `SystemAdditionalEnvironment.INSTANCE` 的包装器"。

13. **[前缀不一致] ObjectEnvironment 枚举忽略 prefix**：`getProperty` 会按 `prefix` 剥离，但 `getPropertyNames`/
    `getAllProperties` 直接返回对象内部路由键（`wrapPrefix` 未被使用）。当 `prefix` 非空时，通过
    `Binder.extractPrefixFlatMap` 按前缀提取会匹配不到任何键；另 `unwarpPrefix` 为拼写错误（应为 unwrap）。

14. **[绑定管线弱点] Binder 异常与边界处理**：
    - `bind` 对 POJO 逐字段 `try/catch` 后 `printStackTrace` 吞掉并继续，字段绑定失败无感知；
    - `level` 超过 20 层时静默返回 `null` 或部分构造的空实例（`level - 1 < 0` 直接返回实例）；
    - Iterable/数组回退上一级时 `int lidx = prefix.lastIndexOf("."); prefix.substring(0, lidx)`，若顶层绑定前缀不含 `.`
      （如直接绑定根列表）`lidx == -1` 会抛 `StringIndexOutOfBoundsException`；
    - `extractPrefixFlatMap` 用原始 `prefix.split` 的段数索引规范化后的 `name.split` 结果，若原始键名中无意义空段被过滤或段数不一致，剥离结果可能错位；
    - 对未配置任何前缀属性且无默认值的基元类型字段，`tryConvertAsType(null/"")` 结果依赖转换器实现，可能写入 null 或默认值。

15. **[隐性依赖] POM 未直接声明 i2f-convert / i2f-typeof**：`Binder` 直接 import `i2f.convert.obj.ObjectConvertor` 与
    `i2f.typeof.TypeOf/TypeToken`，当前依赖由 `i2f-reflect`、`i2f-serialize-impl` 传递提供；一旦上游依赖调整将直接编译失败，应显式声明。

16. **[并发语义] ObjectEnvironment 目标对象无同步**：`target` 为外部传入的可变对象，`getProperty`/`getPropertyNames`
    未加同步；并发修改目标或在遍历期间改变结构可能得到不一致结果；`Binder` 本身无状态，可复用。

---

## 总结

`i2f-environment-impl` 是 `i2f-environment-std` 契约的默认实现层，共 2 个子包 5 个类约 890 行：

- **`SystemAdditionalEnvironment`**：单例实现 `IWritableEnvironment`，静态块一次性采集 15 项 JVM 运行时/编译/操作系统信息、
  `-D`/`--` 启动参数、`env.path` 指定的类路径 properties，并通过 `ServiceLoader<IEnvironmentProvider>` 与宽松 JSON（
  `.jsonc`/`.json`）装载扩展环境；`getProperty` 按"实例 map → System 属性 → 环境变量 → 静态快照 → SPI/JSON 环境 →
  规整环境变量"多来源查找，`setProperty` 双写实例层与 `System.setProperty`（null 值仅删实例层），`getPropertyNames` 汇总全量系统键。
- **`ListableDelegateEnvironment`**：`CopyOnWriteArrayList` 委托链（默认含 `SystemAdditionalEnvironment.INSTANCE`），单键读取首个非
  null 胜出、枚举反向合并，但仍无公开的链增删方法。
- **`ObjectEnvironment` + `IEnvironmentProvider`**：以 `Visitor` 点路径访问任意对象/宽松 JSON 树，枚举经
  `ObjectRouteResolver` 产出路由键；SPI 为静态环境链提供可扩展来源。
- **`Binder`**：绑定器管线，支持前缀平铺、对象树还原、六种键名风格与笛卡尔暴力回退，按类型分派绑定基元/日期/Map/Iterable/数组/POJO（默认
  20 层）。

主要风险集中在：`getEnvJsonFile` 无扩展名崩溃、静态块 MXBean 空值异常、空串/删除/优先级的语义差异、`getPropertyNames` 全量系统键与
`Binder` 笛卡尔搜索的性能、`ObjectEnvironment` prefix 枚举不一致，以及 `Binder` 字段级异常吞噬与隐性依赖。
