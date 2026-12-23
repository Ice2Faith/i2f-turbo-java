package i2f.spring.inject;

import i2f.context.std.IContext;
import i2f.environment.std.IEnvironment;
import i2f.inject.Injector;
import i2f.inject.data.RequireBeanDefinition;
import i2f.inject.data.RequirePropertyDefinition;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.LocalVariableTableParameterNameDiscoverer;

import javax.annotation.Resource;
import java.lang.reflect.*;

/**
 * @author Ice2Faith
 * @date 2026/12/23 16:32
 * @desc
 */
public class SpringInjector extends Injector {
    private static final LocalVariableTableParameterNameDiscoverer DISCOVERER = new LocalVariableTableParameterNameDiscoverer();

    @Override
    public String extractParameterVisitExpression(Parameter parameter) {
        Executable executable = parameter.getDeclaringExecutable();
        if (executable instanceof Method) {
            Method method = (Method) executable;
            String[] names = DISCOVERER.getParameterNames(method);
            if (names != null) {
                Parameter[] parameters = method.getParameters();
                for (int i = 0; i < parameters.length; i++) {
                    if (parameter.equals(parameters[i])) {
                        return names[i];
                    }
                }
            }
        } else if (executable instanceof Constructor) {
            Constructor<?> constructor = (Constructor<?>) executable;
            String[] names = DISCOVERER.getParameterNames(constructor);
            if (names != null) {
                Parameter[] parameters = constructor.getParameters();
                for (int i = 0; i < parameters.length; i++) {
                    if (parameter.equals(parameters[i])) {
                        return names[i];
                    }
                }
            }
        }
        return super.extractParameterVisitExpression(parameter);
    }

    @Override
    public Object postConstruct(Object obj, IContext ctx, IEnvironment env) throws Exception {
        Object ret = super.postConstruct(obj, ctx, env);
        if (ret instanceof InitializingBean) {
            InitializingBean bean = (InitializingBean) ret;
            bean.afterPropertiesSet();
        }

        return ret;
    }

    @Override
    public Object preDestroy(Object obj, IContext ctx, IEnvironment env) throws Exception {
        return super.preDestroy(obj, ctx, env);
    }

    @Override
    protected RequirePropertyDefinition parseRequireProperty(AnnotatedElement elem) {
        Value ann = elem.getAnnotation(Value.class);
        if (ann == null) {
            return super.parseRequireProperty(elem);
        }
        String value = ann.value();
        RequirePropertyDefinition def = parseRequireProperty(value);
        if (def != null) {
            return def;
        }
        return super.parseRequireProperty(elem);
    }

    @Override
    protected RequireBeanDefinition parseRequireBean(Field field) {
        Autowired ann = field.getAnnotation(Autowired.class);
        Resource resAnn = field.getAnnotation(Resource.class);
        if (ann == null && resAnn == null) {
            return super.parseRequireBean(field);
        }

        RequireBeanDefinition def = new RequireBeanDefinition();
        def.setName(null);
        def.setRequire(true);
        def.setType(field.getType());

        if (ann != null) {
            def.setRequire(ann.required());
        }

        Qualifier quaAnn = field.getAnnotation(Qualifier.class);
        if (quaAnn != null) {
            def.setName(quaAnn.value());
        }

        return def;
    }

    @Override
    protected RequireBeanDefinition parseRequireBean(Parameter parameter) {
        Autowired ann = parameter.getAnnotation(Autowired.class);
        if (ann == null) {
            return super.parseRequireBean(parameter);
        }

        RequireBeanDefinition def = new RequireBeanDefinition();
        def.setName(null);
        def.setType(parameter.getType());
        def.setRequire(ann.required());

        Qualifier quaAnn = parameter.getAnnotation(Qualifier.class);
        if (quaAnn != null) {
            def.setName(quaAnn.value());
        }

        return def;
    }
}
