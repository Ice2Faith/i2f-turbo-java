---
name: create_tool
description: 指导或帮助用户创建一个tool工具，并安装到系统中使用
version: 1.0
author: Ice2Faith
---

# Tool 创建与安装

- tool 是一个定义用来为 LLM 提供与外部交互的能力
- 本质上是基于 LLM 的通信契约，由对应的 Agent 工具对工具的调用契约
- 进行对应工具调用，然后将调用结果再返回给 LLM 进行推理的过程

## Tool 创建

- 本方案是基于 springboot 运行环境的
- 使用 groovy 作为工具的编程语言
- 基于注解定义的工具
- 环境将会定期从固定的目录加载所有的 groovy 脚本
- 将其加载为工具

### 存放目录

- 默认存放在 `${user.dir}/tools` 目录下

### 运作逻辑

- 运行环境将会定期扫描存放目录
- 按修改时间增量加载所有 groovy 脚本
- 然后解析为 groovy 的 class 对象
- 之后实例化这个 class 为一个对象
- 之后，使用 spring 提供的注入能力
- 尝试将 spring 中的 bean 注入到这个对象中
- 因此，可以使用 `@Autowired` 等进行 bean 注入
- 可以使用 `@Value` 等进行环境变量注入

### 编写注意事项

- 【强制】类名以 `Tool` 结尾，这样能够避免与现有 Java 类冲突
- 【强制】类上添加 `@Tools` 注解，标注这是一个 Tool 工具类
- 【建议】类上的 `@Tools` 注解，标注合适的 `tags` ，适用于本类中所有的 `@Tool` 方法
- 【强制】类中的方法只有被 `@Tool` 注解标志，才会认为是一个需要暴露给 LLM 的 Tool 工具
- 【建议】方法上的 `@Tool` 注解，标注适合本方法的 `tags`
- 【强制】`tags` 优先使用 `AiTags` 中定义的常量，其次才考虑字符串常量
- 【强制】如果工具的调用不会产生任何副作用（写入、更新、费用、耗时长等），那么添加 `AiTags.AUTO_VALUE` 的 tag 说明可以自动执行
- 【建议】因为是 springboot 环境，因此你可以使用的依赖包，都在 `${user.dir}/lib` 下面，其中 `AiTags`,`@Tools`,`@Tool` 等都在
  `i2f-ai-std` 这个依赖中
- 【强制】再 `@Tool` 的工具方法上，应该对参数使用 `@ToolParam` 标注工具的每个参数，指定 `value` 用于反射绑定参数（防止参数名被擦除），指定
  `description` 用于描述参数
- 【强制】返回值，应该是 `CharSequence` , 或者是可以被 JSON 序列化的对象
- 【强制】报错消息，允许直接抛出异常，但是异常的错误信息，应该具有引导性，通过错误信息引导 LLM 正确使用，包括参数错误，那么参数应该是怎么样的等
- 【建议】返回值，如果返回值需要配合技能、其他工具使用，建议额外返回一个 `hints` 字段，在字段中说明返回值的使用方式，用于引导
  LLM 更好的正确的使用返回值
- 【建议】如果你需要额外的依赖包，你可以直接将 jar 包放到 `${user.dir}/plugins` 目录下

### 示例 Tool

- 这里，以一个简单的回显为例
- 其中包括了怎么注入spring环境

````groovy
import i2f.ai.std.tags.AiTags
import i2f.ai.std.tool.annotations.Tool
import i2f.ai.std.tool.annotations.ToolParam
import i2f.ai.std.tool.annotations.Tools
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

@Component
@Tools(tags = [
        AiTags.CODEC_VALUE
])
public class EchoTool {
    @Autowired
    private Environment environment;

    @Autowired
    private ApplicationContext applicationContext;

    @Tool(
            tags = [
                    AiTags.AUTO_VALUE
            ],
            description = "echo content"
    )
    String echo(@ToolParam(value = "text", description = "the text")
                        String text) {
        return text;
    }

    Environment getEnvironment() {
        return environment
    }

    void setEnvironment(Environment environment) {
        this.environment = environment
    }

    ApplicationContext getApplicationContext() {
        return applicationContext
    }

    void setApplicationContext(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext
    }
}
````

## tool 的安装

- 一般情况下，tool 都存放在 ${user.dir} 目录下的一个总目录中
- 一般这个目录被命名为 `.tools` 或者 `tools`，默认是 `tools`
- 如果有这个目录，并且有权限操作，可以将创建的创建的技能移动到此目录下
- 否则，应该告知用户创建好的技能的路径，让用户自行添加到自己的技能存放目录中
- 另外要提示用户，如果系统没有加载到技能，应该检查存放路径或是重启自己的应用
