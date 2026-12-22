package i2f.spring.enviroment;

import i2f.environment.std.IEnvironment;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.*;

import java.util.*;

/**
 * @author Ice2Faith
 * @date 2024/8/9 10:19
 * @desc
 */
@Data
@NoArgsConstructor
public class SpringEnvironment implements IEnvironment, EnvironmentAware {
    protected Environment environment;

    public SpringEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public String getProperty(String name) {
        return environment.getProperty(name);
    }

    @Override
    public List<String> getPropertyNames() {
        Set<String> ret = new LinkedHashSet<>();
        ConfigurableEnvironment env = (ConfigurableEnvironment) environment;
        Map<String, Object> envMap = env.getSystemEnvironment();
        if (envMap != null) {
            ret.addAll(envMap.keySet());
        }
        Map<String, Object> sysMap = env.getSystemProperties();
        if (sysMap != null) {
            ret.addAll(sysMap.keySet());
        }
        MutablePropertySources sources = env.getPropertySources();
        if (sources != null) {
            for (PropertySource<?> source : sources) {
                if (source instanceof EnumerablePropertySource) {
                    EnumerablePropertySource<?> enumerablePropertySource = (EnumerablePropertySource<?>) source;
                    String[] propertyNames = enumerablePropertySource.getPropertyNames();
                    ret.addAll(Arrays.asList(propertyNames));
                    continue;
                }
                String name = source.getName();
                Object target = source.getSource();
                if (target instanceof Properties) {
                    Properties properties = (Properties) target;
                    for (Map.Entry<Object, Object> entry : properties.entrySet()) {
                        ret.add(String.valueOf(entry.getKey()));
                    }
                    continue;
                }
                if (target instanceof Map) {
                    Map<?, ?> map = (Map<?, ?>) target;
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        ret.add(String.valueOf(entry.getKey()));
                    }
                    continue;
                }

            }
        }
        return new ArrayList<>(ret);
    }

    public List<String> getActiveProfiles() {
        String[] activeProfiles = environment.getActiveProfiles();
        return new ArrayList<>(Arrays.asList(activeProfiles));
    }

    public List<String> getSourceNames() {
        List<String> ret = new ArrayList<>();
        ConfigurableEnvironment env = (ConfigurableEnvironment) environment;
        MutablePropertySources sources = env.getPropertySources();
        for (PropertySource<?> source : sources) {
            String name = source.getName();
            ret.add(name);
        }
        return ret;
    }
}
