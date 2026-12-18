package i2f.springboot.ai.services;

import i2f.ai.std.service.annotations.AiService;
import i2f.ai.std.service.proxy.AiServiceDynamicProxyHandler;
import i2f.spring.core.SpringContext;
import i2f.springboot.ai.common.AiCommonAutoConfiguration;
import i2f.springboot.ai.services.properties.AiProxyServiceProperties;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.GenericBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.ClassMetadata;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;

import java.util.*;

/**
 * @author Ice2Faith
 * @date 2025/7/23 14:58
 */
@AutoConfigureAfter(AiCommonAutoConfiguration.class)
@ConditionalOnExpression("${i2f.springboot.ai.proxy.enable:true} and !${i2f.springboot.ai.proxy.hitl.enable:false}")
@Configuration
@Slf4j
@Data
@EnableConfigurationProperties({
        AiProxyServiceProperties.class
})
public class AiServiceProxyInterfaceAutoConfiguration
        implements ApplicationContextAware, EnvironmentAware, BeanDefinitionRegistryPostProcessor {
    private ApplicationContext applicationContext;

    private Environment environment;

    @ConditionalOnExpression("${i2f.springboot.ai.proxy.handler.enable:true}")
    @ConditionalOnMissingBean(AiServiceDynamicProxyHandler.class)
    @Bean
    public AiServiceDynamicProxyHandler aiServiceDynamicProxyHandler() {
        return new AiServiceDynamicProxyHandler(new SpringContext(applicationContext));
    }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry beanDefinitionRegistry) throws BeansException {
        try {
            PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
            List<String> packages = new ArrayList<>();
            Binder binder = Binder.get(environment);
            AiProxyServiceProperties aiProxyServiceProperties = binder.bind(AiProxyServiceProperties.CONFIG_PREFIX, AiProxyServiceProperties.class)
                    .orElseGet(AiProxyServiceProperties::new);
            List<String> mapperPackages = aiProxyServiceProperties.getServicePackages();
            if (mapperPackages != null && !mapperPackages.isEmpty()) {
                packages.addAll(mapperPackages);
            } else {
                packages.add("**.ai.**");
                packages.add("**.service.**");
            }
            Set<Resource> resources = new LinkedHashSet<>();
            for (String item : packages) {
                String path = item.trim();
                if (path.isEmpty()) {
                    continue;
                }
                path = item.replaceAll("\\.", "/");
                if (path.startsWith("/")) {
                    path = path.substring(1);
                }
                if (path.endsWith("/")) {
                    path = path.substring(0, path.length() - 1);
                }
                if (path.isEmpty()) {
                    continue;
                }
                path = "classpath*:/" + path + "/*.class";
                Resource[] arr = resolver.getResources(path);
                if (arr != null) {
                    resources.addAll(Arrays.asList(arr));
                }
            }
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            MetadataReaderFactory readerFactory = new CachingMetadataReaderFactory(resolver);
            for (Resource resource : resources) {
                MetadataReader reader = readerFactory.getMetadataReader(resource);
                ClassMetadata classMetadata = reader.getClassMetadata();
                String className = classMetadata.getClassName();
                Class<?> clazz = null;
                if (clazz == null) {
                    try {
                        clazz = loader.loadClass(className);
                    } catch (Throwable e) {
                        // ignore, because NoClassDefFoundError or other error
                    }
                }
                if (clazz == null) {
                    try {
                        clazz = Class.forName(className);
                    } catch (Throwable e) {
                        // ignore, because NoClassDefFoundError or other error
                    }
                }
                if (clazz == null) {
                    continue;
                }
                if (!clazz.isInterface()) {
                    continue;
                }
                AiService ann = clazz.getDeclaredAnnotation(AiService.class);
                if (ann == null) {
                    continue;
                }
                if (!ann.enable()) {
                    continue;
                }

                String simpleName = clazz.getSimpleName();
                String beanName = simpleName.substring(0, 1).toLowerCase() + simpleName.substring(1);


                GenericBeanDefinition definition = (GenericBeanDefinition) BeanDefinitionBuilder.genericBeanDefinition(clazz)
                        .getRawBeanDefinition();
                definition.getPropertyValues().add("serviceClass", clazz);
                definition.getPropertyValues().add("context", applicationContext);
                definition.setBeanClass(AiServiceProxyInterfaceFactoryBean.class);
                definition.setAutowireMode(GenericBeanDefinition.AUTOWIRE_BY_TYPE);
                definition.setLazyInit(true);
                beanDefinitionRegistry.registerBeanDefinition(beanName, definition);

                log.info("registry ai service bean " + beanName + " of class " + className);
            }
        } catch (Exception e) {
            log.error(e.getMessage(), e);
        }
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory configurableListableBeanFactory) throws BeansException {

    }
}
