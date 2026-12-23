package i2f.inject.annotaions;

import java.lang.annotation.*;


/**
 * @author Ice2Faith
 * @date 2026/12/23 16:33
 * @desc 从环境中取属性
 * value写法和spring的 @Value 一致
 * 都是 ${propertyName:defaultValue}
 * 区别
 * 可以直接绑定复杂数据类型，使用 binder 实现
 * 绑定复杂数据类型时，一般就不需要默认值
 * 也就是和 spring 的 ConfigurationProperties.prefix 作用一致
 */
@Target({
        ElementType.FIELD,
        ElementType.PARAMETER,
})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface EnvValue {
    String value();
}
