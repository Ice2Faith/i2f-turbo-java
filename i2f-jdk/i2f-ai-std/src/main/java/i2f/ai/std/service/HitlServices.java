package i2f.ai.std.service;

import i2f.ai.std.service.proxy.HitlServiceDynamicProxyHandler;
import i2f.ai.std.tool.schema.JsonSchemaAnnotationResolver;
import i2f.context.std.INamingContext;
import i2f.proxy.JdkProxyUtil;

/**
 * Hitl 声明式服务工厂
 * <p>
 * 将接口代理为声明式 AI 服务，底层由 {@link i2f.ai.std.agent.HitlAgent} 驱动，
 * 通过 {@link HitlServiceDynamicProxyHandler} 解析 {@code i2f.ai.std.service.annotations.*} 注解、
 * 方法参数注入与会话执行。
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Hitl 声明式服务工厂
 */
public class HitlServices {
    /**
     * 创建声明式服务代理（使用默认注解解析器）
     *
     * @param type    服务接口类型
     * @param context 用于按名称/类型查找 HitlAgent 与工具 Bean 的命名上下文
     * @param <T>     服务接口泛型
     * @return 接口的 JDK 动态代理实例
     */
    public static <T> T create(Class<T> type, INamingContext context) {
        return create(type, new HitlServiceDynamicProxyHandler(context));
    }

    /**
     * 创建声明式服务代理（指定注解解析器）
     *
     * @param type     服务接口类型
     * @param context  用于按名称/类型查找 HitlAgent 与工具 Bean 的命名上下文
     * @param resolver JSON Schema 注解解析器
     * @param <T>      服务接口泛型
     * @return 接口的 JDK 动态代理实例
     */
    public static <T> T create(Class<T> type, INamingContext context, JsonSchemaAnnotationResolver resolver) {
        return create(type, new HitlServiceDynamicProxyHandler(context, resolver));
    }

    /**
     * 使用已配置的处理器创建声明式服务代理
     *
     * @param type    服务接口类型
     * @param handler 代理处理器
     * @param <T>     服务接口泛型
     * @return 接口的 JDK 动态代理实例
     */
    public static <T> T create(Class<T> type, HitlServiceDynamicProxyHandler handler) {
        return JdkProxyUtil.proxy(type, handler);
    }
}
