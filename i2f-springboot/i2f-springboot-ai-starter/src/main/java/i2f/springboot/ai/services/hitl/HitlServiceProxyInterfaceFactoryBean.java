package i2f.springboot.ai.services.hitl;

import i2f.ai.std.agent.hitl.service.HitlServiceDynamicProxyHandler;
import i2f.ai.std.agent.hitl.service.HitlServices;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.context.ApplicationContext;

/**
 * Hitl 声明式服务代理接口工厂
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Hitl 声明式服务代理接口工厂
 */
@Data
@NoArgsConstructor
public class HitlServiceProxyInterfaceFactoryBean<T> implements FactoryBean<T> {
    private Class<T> serviceClass;
    private ApplicationContext context;

    @Override
    public T getObject() throws Exception {
        HitlServiceDynamicProxyHandler handler = context.getBean(HitlServiceDynamicProxyHandler.class);
        return HitlServices.create(serviceClass, handler);
    }

    @Override
    public boolean isSingleton() {
        return true;
    }

    @Override
    public Class<?> getObjectType() {
        return serviceClass;
    }
}
