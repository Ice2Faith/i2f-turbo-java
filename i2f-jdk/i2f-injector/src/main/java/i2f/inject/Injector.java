package i2f.inject;

import i2f.context.std.IContext;
import i2f.context.std.INamingContext;
import i2f.environment.bind.Binder;
import i2f.environment.std.IEnvironment;
import i2f.inject.annotaions.CtxInject;
import i2f.inject.annotaions.CtxQualifier;
import i2f.inject.annotaions.EnvValue;
import i2f.inject.data.ParameterInjectResult;
import i2f.inject.data.RequireBeanDefinition;
import i2f.inject.data.RequirePropertyDefinition;
import i2f.reflect.ReflectResolver;
import i2f.reflect.RichConverter;
import i2f.reflect.vistor.Visitor;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.annotation.Resource;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Function;

/**
 * @author Ice2Faith
 * @date 2026/12/23 14:13
 * @desc injector 注入器
 * 适用于对 bean 进行参数注入
 * 适配构造器注入、setter注入、属性注入
 * 支持容器注入、环境属性注入
 * 额外支持参数列表注入
 * ---------------------------
 * 可以使用于 bean 构造
 * 或者是在代理中进行参数填充
 */
public class Injector {

    public <T> T inject(Class<T> type, IContext ctx, IEnvironment env, boolean ignoreMissing) throws Exception {
        Set<Constructor<Object>> constructors = ReflectResolver.getConstructors(type);
        List<Constructor<Object>> list = new ArrayList<>();
        for (Constructor<Object> item : constructors) {
            if (!Modifier.isPublic(item.getModifiers())) {
                continue;
            }
            list.add(item);
        }

        Object obj = null;
        if (!list.isEmpty()) {
            // 最大参数构造器注入
            list.sort(Comparator.comparing(Constructor::getParameterCount));
            Constructor<Object> constructor = list.get(list.size() - 1);
            if (constructor.getParameterCount() > 0) {
                ParameterInjectResult result = injectParameters(constructor, ctx, env, false, ignoreMissing);
                if (result.isNeedInject()) {
                    obj = constructor.newInstance(result.getArgs());
                }
            }
        }

        if (obj == null) {
            obj = ReflectResolver.getInstance(type);
        }

        Object ret = inject(obj, ctx, env, ignoreMissing);
        return (T) ret;
    }

    public Object inject(Object obj, IContext ctx, IEnvironment env, boolean ignoreMissing) throws Exception {
        if (obj == null) {
            return null;
        }
        Class<?> clazz = obj.getClass();
        // setter 注入
        Map<Method, Class<?>> methods = ReflectResolver.getMethods(clazz);
        for (Method method : methods.keySet()) {
            int cnt = method.getParameterCount();
            if (cnt == 0) {
                continue;
            }
            if (Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            Class<?> returnType = method.getReturnType();
            if (!Void.class.equals(returnType)
                    && !void.class.equals(returnType)) {
                continue;
            }
            ParameterInjectResult result = injectParameters(method, ctx, env, false, ignoreMissing);
            if (result.isNeedInject()) {
                ReflectResolver.invokeMethodeDirect(obj, method, result.getArgs());
            }
        }

        // 字段注入
        Map<Field, Class<?>> fields = ReflectResolver.getFields(clazz);
        for (Field field : fields.keySet()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            RequireBeanDefinition def = parseRequireBean(field);
            if (def != null) {
                Object bean = getBean(def, ctx);
                if (bean == null) {
                    Object oldVal = ReflectResolver.valueGet(obj, field);
                    if (oldVal != null) {
                        continue;
                    }
                }
                if (bean == null && def.isRequire()) {
                    if (!ignoreMissing) {
                        throw new IllegalArgumentException("missing bean " + field.getType() + " on field " + clazz.getName() + "." + field.getName());
                    }
                }
                if (bean != null) {
                    ReflectResolver.valueSet(obj, field, bean);
                }
                continue;
            }
            RequirePropertyDefinition propDef = parseRequireProperty(field);
            if (propDef != null) {
                Object value = bindProperty(propDef, field.getGenericType(), env);
                if (value == null && propDef.getDefVal() == null) {
                    if (!ignoreMissing) {
                        throw new IllegalArgumentException("missing property " + propDef.getName() + " on field " + clazz.getName() + "." + field.getName());
                    }
                }
                if (value != null) {
                    try {
                        Object val = RichConverter.convert2Type(value, field.getGenericType());
                        ReflectResolver.valueSet(obj, field, val);
                    } catch (Exception e) {
                        // ignore
                    }
                }
                continue;
            }
            Object oldVal = ReflectResolver.valueGet(obj, field);
            if (oldVal == null) {
                try {
                    Object bean = ctx.getBean(field.getType());
                    if (bean != null) {
                        ReflectResolver.valueSet(obj, field, bean);
                    }
                } catch (Exception e) {
                    // ignore
                }
            }
        }
        return obj;
    }

    public ParameterInjectResult injectParameters(Method method, IContext ctx, IEnvironment env, boolean forceInject, boolean ignoreMissing) {
        return injectParameters(method.getParameters(), ctx, env, forceInject, ignoreMissing,
                null);
    }

    public ParameterInjectResult injectParameters(Constructor<?> constructor, IContext ctx, IEnvironment env, boolean forceInject, boolean ignoreMissing) {
        return injectParameters(constructor.getParameters(), ctx, env, forceInject, ignoreMissing,
                null);
    }

    /**
     * @param parameters             需要注入的参数列表
     * @param ctx                    bean的容器
     * @param env                    属性环境
     * @param forceInject            强制注入，开启后，无论是否有容器与环境相关注解，都进行注入
     * @param ignoreMissing          忽略找不到值的参数，不忽略则会抛出异常
     * @param parameterValueSupplier 不从容器与环境取值时的额外取值手段，可以为 null
     * @return
     */
    public ParameterInjectResult injectParameters(Parameter[] parameters, IContext ctx, IEnvironment env, boolean forceInject, boolean ignoreMissing,
                                                  Function<Parameter, Object> parameterValueSupplier) {
        ParameterInjectResult ret = new ParameterInjectResult();
        Object[] args = new Object[parameters.length];

        boolean needInject = false;
        List<Object> requireList = new ArrayList<>();
        for (Parameter item : parameters) {
            RequireBeanDefinition def = parseRequireBean(item);
            if (def != null) {
                requireList.add(def);
                needInject = true;
                continue;
            }

            RequirePropertyDefinition propDef = parseRequireProperty(item);
            if (propDef != null) {
                requireList.add(propDef);
                needInject = true;
                continue;
            }

            requireList.add(null);
        }
        if (needInject || forceInject) {
            for (int i = 0; i < parameters.length; i++) {
                Parameter item = parameters[i];
                Object val = null;
                Object req = requireList.get(i);
                if (req instanceof RequireBeanDefinition) {
                    RequireBeanDefinition def = (RequireBeanDefinition) req;
                    boolean required = true;
                    try {
                        val = getBean(def, ctx);
                        required = def.isRequire();
                    } catch (Exception e) {
                        // ignore
                    }
                    if (val == null && required) {
                        if (!ignoreMissing) {
                            throw new IllegalArgumentException("missing bean " + item.getType() + " at parameter[" + i + "] , on " + extractParameterMissingErrorMessageLocation(item));
                        }
                    }
                } else if (req instanceof RequirePropertyDefinition) {
                    RequirePropertyDefinition propDef = (RequirePropertyDefinition) req;
                    val = bindProperty(propDef, item.getType(), env);
                    if (val == null && propDef.getDefVal() == null) {
                        if (!ignoreMissing) {
                            throw new IllegalArgumentException("missing property " + propDef.getName() + " at parameter[" + i + "] , on " + extractParameterMissingErrorMessageLocation(item));
                        }
                    }
                    if (val != null) {
                        try {
                            val = RichConverter.convert2Type(val, item.getType());
                        } catch (Exception e) {
                            // ignore
                        }
                    }
                } else {
                    if (parameterValueSupplier == null) {
                        try {
                            val = ctx.getBean(item.getType());
                        } catch (Exception e) {
                            // ignore
                        }
                    }
                    if (val == null && parameterValueSupplier == null) {
                        if (!ignoreMissing) {
                            throw new IllegalArgumentException("missing value  at parameter[" + i + "] , on " + extractParameterMissingErrorMessageLocation(item));
                        }
                    }
                    if (parameterValueSupplier != null) {
                        val = parameterValueSupplier.apply(item);
                    }
                }
                args[i] = RichConverter.convert(val, item.getType());
            }

        }

        ret.setNeedInject(needInject || forceInject);
        ret.setArgs(args);

        return ret;
    }

    public Object[] prepareParameterArgs(Parameter[] parameters, IContext ctx, IEnvironment env, Object rootObject) {
        ParameterInjectResult ret = injectParameters(parameters, ctx, env, true, true,
                e -> {
                    String expression = extractParameterVisitExpression(e);
                    Visitor visitor = Visitor.visit(expression, rootObject);
                    return visitor.get();
                });
        return ret.getArgs();
    }

    public String extractParameterVisitExpression(Parameter parameter) {
        return parameter.getName();
    }

    public Object postConstruct(Object obj, IContext ctx, IEnvironment env) throws Exception {
        if (obj == null) {
            return null;
        }
        Class<?> clazz = obj.getClass();
        Map<Method, Class<?>> methods = ReflectResolver.getMethods(clazz);
        for (Method method : methods.keySet()) {
            if (Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            if (!isPostConstructMethod(method)) {
                continue;
            }
            if (method.getParameterCount() > 0) {
                ParameterInjectResult result = injectParameters(method, ctx, env, true, false);
                ReflectResolver.invokeMethodeDirect(obj, method, result.getArgs());
            } else {
                ReflectResolver.invokeMethodeDirect(obj, method);
            }
        }

        return obj;
    }

    public Object preDestroy(Object obj, IContext ctx, IEnvironment env) throws Exception {
        if (obj == null) {
            return null;
        }
        Class<?> clazz = obj.getClass();
        Map<Method, Class<?>> methods = ReflectResolver.getMethods(clazz);
        for (Method method : methods.keySet()) {
            if (Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            if (!isPreDestroyMethod(method)) {
                continue;
            }
            if (method.getParameterCount() > 0) {
                ParameterInjectResult result = injectParameters(method, ctx, env, true, false);
                ReflectResolver.invokeMethodeDirect(obj, method, result.getArgs());
            } else {
                ReflectResolver.invokeMethodeDirect(obj, method);
            }
        }

        return obj;
    }

    public Object getBean(RequireBeanDefinition def, IContext ctx) {
        try {
            String name = def.getName();
            if (name != null && !name.isEmpty()) {
                if (ctx instanceof INamingContext) {
                    INamingContext namingCtx = (INamingContext) ctx;
                    return namingCtx.getBean(name);
                }
            }
            return ctx.getBean(def.getType());
        } catch (Exception e) {
            return null;
        }
    }

    public String getProperty(RequirePropertyDefinition def, IEnvironment env) {
        try {
            String name = def.getName();
            Binder binder = new Binder();
            String value = binder.getProperty(name, env);
            if (value != null) {
                return value;
            }
            return def.getDefVal();
        } catch (Exception e) {
            return null;
        }
    }

    public Object bindProperty(RequirePropertyDefinition def, Type type, IEnvironment env) {
        try {
            String name = def.getName();
            Binder binder = new Binder();
            Object value = binder.bind(name, type, env);
            if (value != null) {
                return value;
            }
            return def.getDefVal();
        } catch (Exception e) {
            return null;
        }
    }

    protected String extractParameterMissingErrorMessageLocation(Parameter parameter) {
        Executable executable = parameter.getDeclaringExecutable();
        return executable.getClass().getSimpleName() + " " + executable.getDeclaringClass().getName() + "." + executable.getName() + "(" + executable.getParameterCount() + ")";
    }

    protected boolean isPostConstructMethod(Method method) {
        PostConstruct ann = method.getAnnotation(PostConstruct.class);
        if (ann != null) {
            return true;
        }

        return false;
    }

    protected boolean isPreDestroyMethod(Method method) {
        PreDestroy ann = method.getAnnotation(PreDestroy.class);
        if (ann != null) {
            return true;
        }

        return false;
    }

    protected RequirePropertyDefinition parseRequireProperty(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }

        value = value.trim();
        if (value.isEmpty()) {
            return null;
        }

        if (value.startsWith("${")) {
            value = value.substring(2, value.length() - 1);
        }

        if (value.isEmpty()) {
            return null;
        }

        String[] arr = value.split(":", 2);

        RequirePropertyDefinition def = new RequirePropertyDefinition();
        def.setName(arr[0].trim());
        def.setDefVal(arr.length > 1 ? arr[1] : null);

        return def;
    }

    protected RequirePropertyDefinition parseRequireProperty(AnnotatedElement elem) {
        EnvValue ann = elem.getAnnotation(EnvValue.class);
        if (ann == null) {
            return null;
        }
        String value = ann.value();
        return parseRequireProperty(value);
    }

    protected RequireBeanDefinition parseRequireBean(Field field) {
        CtxInject ann = field.getAnnotation(CtxInject.class);
        Resource resAnn = field.getAnnotation(Resource.class);
        if (ann == null && resAnn == null) {
            return null;
        }

        RequireBeanDefinition def = new RequireBeanDefinition();
        def.setName(null);
        def.setRequire(true);
        def.setType(field.getType());

        if (ann != null) {
            def.setRequire(ann.required());
        }

        CtxQualifier quaAnn = field.getAnnotation(CtxQualifier.class);
        if (quaAnn != null) {
            def.setName(quaAnn.value());
        }

        return def;
    }

    protected RequireBeanDefinition parseRequireBean(Parameter parameter) {
        CtxInject ann = parameter.getAnnotation(CtxInject.class);
        if (ann == null) {
            return null;
        }

        RequireBeanDefinition def = new RequireBeanDefinition();
        def.setName(null);
        def.setType(parameter.getType());
        def.setRequire(ann.required());

        CtxQualifier quaAnn = parameter.getAnnotation(CtxQualifier.class);
        if (quaAnn != null) {
            def.setName(quaAnn.value());
        }

        return def;
    }
}
