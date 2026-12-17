package i2f.springboot.ops.common.mixed;

import i2f.springboot.ops.common.OpsConsts;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

/**
 * @author Ice2Faith
 * @date 2026/11/21 17:37
 * @desc
 */
@ConditionalOnClass(FilterRegistrationBean.class)
@ConditionalOnExpression("${i2f.springboot.ops.mixed-path.enable:true}")
@Data
@NoArgsConstructor
@Slf4j
@Configuration
public class OpsMixedUrlPathAutoConfiguration {
    @Autowired
    private Environment environment;

    @Bean
    public FilterRegistrationBean<MixedDecodeUrlPathFilter> mixedDecodeUrlPathFilterFilterRegistrationBean() {
        FilterRegistrationBean<MixedDecodeUrlPathFilter> registry = new FilterRegistrationBean<>();

        String basePath = environment.getProperty(OpsConsts.BASE_URL_PROPERTY, OpsConsts.DEFAULT_BASE_URL);
        String urlPattern = basePath + "/*";

        MixedDecodeUrlPathFilter filter = new MixedDecodeUrlPathFilter();
        filter.setBasePath(basePath);
        filter.setMixedSubPath("/api");

        registry.setFilter(filter);
        registry.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registry.addUrlPatterns(urlPattern);
        log.info("ops mixed-path filter registered on url-pattern: " + urlPattern);
        return registry;
    }
}
