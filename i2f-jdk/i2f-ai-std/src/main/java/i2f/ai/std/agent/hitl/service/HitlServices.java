package i2f.ai.std.agent.hitl.service;

import i2f.ai.std.tool.schema.JsonSchemaAnnotationResolver;
import i2f.context.std.INamingContext;
import i2f.proxy.JdkProxyUtil;

/**
 * Hitl 声明式服务工厂（复刻 AiServices，底层由 HitlAgent 驱动）
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Hitl 声明式服务工厂
 */
public class HitlServices {
    public static <T> T create(Class<T> type, INamingContext context) {
        return create(type, new HitlServiceDynamicProxyHandler(context));
    }

    public static <T> T create(Class<T> type, INamingContext context, JsonSchemaAnnotationResolver resolver) {
        return create(type, new HitlServiceDynamicProxyHandler(context, resolver));
    }

    public static <T> T create(Class<T> type, HitlServiceDynamicProxyHandler handler) {
        return JdkProxyUtil.proxy(type, handler);
    }
}
