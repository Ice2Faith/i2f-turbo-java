package i2f.springboot.ops.xproc4j.helper;

import i2f.reflect.ReflectResolver;
import i2f.springboot.ops.common.OpsException;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * @author Ice2Faith
 * @date 2025/12/5 9:45
 * @desc
 */
@Data
@NoArgsConstructor
@Component
public class XProc4jHelper {

    @Autowired
    private ApplicationContext applicationContext;

    public static final String EXECUTOR_CLASS_NAME = "JdbcProcedureExecutor";
    public static final String METHOD_GET_META_MAP = "getMetaMap";
    public static final String METHOD_CALL = "call";
    public static final String METHOD_EVAL_SCRIPT = "evalScript";
    public static final String METHOD_CREATE_PARAMS = "createParams";
    public static final String METHOD_APPLY_THREAD_LOG_APPENDER = "applyThreadLogAppender";
    public static final String METHOD_DEBUG_THREAD = "debugThread";

    public static String DATASOURCES = "datasources";

    private final AtomicBoolean hasInitHolder = new AtomicBoolean(false);
    private final AtomicReference<Object> executorHolder = new AtomicReference<>();
    private final AtomicReference<Method> metasMapMethodHolder = new AtomicReference<>();
    private final AtomicReference<Method> callByIdMethodHolder = new AtomicReference<>();
    private final AtomicReference<Method> evalScriptMethodHolder = new AtomicReference<>();
    private final AtomicReference<Method> createParamsMethodHolder = new AtomicReference<>();
    private final AtomicReference<Method> applyThreadLogAppenderMethodHolder = new AtomicReference<>();
    private final AtomicReference<Method> debugThreadMethodHolder = new AtomicReference<>();

    private final AtomicReference<Class<?>> basicExecutorClassHolder = new AtomicReference<>();
    private final AtomicReference<Class<?>> dependencyResolverClassHolder = new AtomicReference<>();

    protected boolean isExecutorClass(Class<?> clazz) {
        String simpleName = clazz.getSimpleName();
        if (!simpleName.contains(EXECUTOR_CLASS_NAME)) {
            return false;
        }
        if (simpleName.equals(EXECUTOR_CLASS_NAME)) {
            return true;
        }
        Class<?> superclass = clazz.getSuperclass();
        if (superclass != null) {
            boolean ok = isExecutorClass(superclass);
            if (ok) {
                return true;
            }
        }
        Class<?>[] interfaces = clazz.getInterfaces();
        if (interfaces != null) {
            for (Class<?> item : interfaces) {
                boolean ok = isExecutorClass(item);
                if (ok) {
                    return true;
                }
            }
        }
        return false;
    }

    public void initHolder() {
        if (hasInitHolder.getAndSet(true)) {
            return;
        }
        try {
            String[] names = applicationContext.getBeanDefinitionNames();
            for (String name : names) {
                try {
                    Object bean = applicationContext.getBean(name);
                    if (isExecutorClass(bean.getClass())) {
                        executorHolder.set(bean);
                        break;
                    }
                } catch (Exception e) {

                }
            }
            Object executor = executorHolder.get();
            Class<?> clazz = executor.getClass();
            try {

                Method getMetaMap = clazz.getMethod(METHOD_GET_META_MAP);
                metasMapMethodHolder.set(getMetaMap);
            } catch (Exception e) {

            }

            try {

                Method call = clazz.getMethod(METHOD_CALL, String.class, Map.class);
                callByIdMethodHolder.set(call);
            } catch (Exception e) {

            }

            try {

                Method evalScript = clazz.getMethod(METHOD_EVAL_SCRIPT, String.class, String.class, Map.class);
                evalScriptMethodHolder.set(evalScript);
            } catch (Exception e) {

            }

            try {

                Method createParams = clazz.getMethod(METHOD_CREATE_PARAMS);
                createParamsMethodHolder.set(createParams);
            } catch (Exception e) {

            }

            try {

                Method createParams = clazz.getMethod(METHOD_APPLY_THREAD_LOG_APPENDER, Consumer.class);
                applyThreadLogAppenderMethodHolder.set(createParams);
            } catch (Exception e) {

            }

            try {

                Method createParams = clazz.getMethod(METHOD_DEBUG_THREAD, Boolean.class);
                debugThreadMethodHolder.set(createParams);
            } catch (Exception e) {

            }

            try {

                Class<?> basicExecutorClass = getBasicExecutorClass(clazz);
                basicExecutorClassHolder.set(basicExecutorClass);
            } catch (Exception e) {

            }

            try {

                Class<?> dependencyClass = getDependencyClassByBasicClass(basicExecutorClassHolder.getClass());
                dependencyResolverClassHolder.set(dependencyClass);
            } catch (Exception e) {

            }
        } catch (Exception e) {

        }
    }

    public Object getExecutor() throws Exception {
        initHolder();
        return executorHolder.get();
    }

    public Map getRawMetasMap() throws Exception {
        initHolder();
        Object executor = executorHolder.get();
        Method method = metasMapMethodHolder.get();
        if (method == null) {
            throw new OpsException("not found method:" + METHOD_GET_META_MAP);
        }
        Map map = (Map) method.invoke(executor);
        return map;
    }

    public Map<String, Map<String, Object>> getMetasMap() throws Exception {
        Map<String, Map<String, Object>> ret = new TreeMap<>();
        Map map = getRawMetasMap();
        for (Object rawKey : map.keySet()) {
            String key = String.valueOf(rawKey);
            Object rawValue = map.get(rawKey);
            LinkedHashMap<String, Object> value = ReflectResolver.bean2map(rawValue, new LinkedHashMap<>());
            value.put("target", null);
            ret.put(key, value);
        }
        return ret;
    }


    public List<?> getDependencyTree(List<String> selectKeys) throws Exception {
        // 通过executor获取基本包名，然后拼接拿到依赖处理类，然后按照反射调用
        initHolder();
        Class<?> dependencyClass = dependencyResolverClassHolder.get();
        if (dependencyClass == null) {
            return new ArrayList<>();
        }

        Map rawMetaMap = getRawMetasMap();
        Object depMap = ReflectResolver.invokeStaticMethod(dependencyClass, "getDependencyMap", rawMetaMap);
        Object graph = ReflectResolver.invokeStaticMethod(dependencyClass, "getDependencyGraph", depMap);
        Object nodeTree = ReflectResolver.invokeStaticMethod(dependencyClass, "createDependencyTree", selectKeys, graph);

        return (List<?>) nodeTree;
    }

    public static final String DEPENDENCY_CLASS_SUFFIX = "reportor.MetaDependencyResolver";

    public Class<?> getDependencyClassByBasicClass(Class<?> basicClass) {
        if (basicClass == null) {
            return null;
        }
        String fullName = basicClass.getName();
        String pkgName = "";
        int idx = fullName.lastIndexOf(".");
        if (idx >= 0) {
            pkgName = fullName.substring(0, idx);
        }
        do {
            String className = pkgName + "." + DEPENDENCY_CLASS_SUFFIX;
            Class<?> clazz = ReflectResolver.loadClass(className);
            if (clazz != null) {
                return clazz;
            }
            idx = pkgName.lastIndexOf(".");
            if (idx >= 0) {
                pkgName = pkgName.substring(0, idx);
            }
        } while (!pkgName.isEmpty());
        return null;
    }

    public Class<?> getBasicExecutorClass(Class<?> clazz) {
        if (clazz == null) {
            return null;
        }
        String name = clazz.getSimpleName();
        if (EXECUTOR_CLASS_NAME.equals(name)) {
            return clazz;
        }
        Class<?> superclass = clazz.getSuperclass();
        if (superclass != null) {
            Class<?> ret = getBasicExecutorClass(superclass);
            if (ret != null) {
                return ret;
            }
        }
        Class<?>[] interfaces = clazz.getInterfaces();
        if (interfaces != null) {
            for (Class<?> anInterface : interfaces) {
                Class<?> ret = getBasicExecutorClass(anInterface);
                if (ret != null) {
                    return ret;
                }
            }
        }
        return null;
    }

    public Map<String, Object> call(String procedureId, Map<String, Object> params) throws Exception {
        if (params == null) {
            params = new HashMap<>();
        }
        initHolder();
        Object executor = executorHolder.get();
        Method method = callByIdMethodHolder.get();
        if (method == null) {
            throw new OpsException("not found method:" + METHOD_CALL);
        }
        Map<String, Object> ret = (Map<String, Object>) method.invoke(executor, procedureId, params);
        return ret;
    }

    public Object evalScript(String lang, String script, Map<String, Object> params) throws Exception {
        if (params == null) {
            params = new HashMap<>();
        }
        initHolder();
        Object executor = executorHolder.get();
        Method method = evalScriptMethodHolder.get();
        if (method == null) {
            throw new OpsException("not found method:" + METHOD_EVAL_SCRIPT);
        }
        Object ret = method.invoke(executor, lang, script, params);
        return ret;
    }

    public Map<String, Object> createParams() throws Exception {
        initHolder();
        Object executor = executorHolder.get();
        Method method = createParamsMethodHolder.get();
        if (method == null) {
            throw new OpsException("not found method:" + METHOD_CREATE_PARAMS);
        }
        Map<String, Object> ret = (Map<String, Object>) method.invoke(executor);
        return ret;
    }

    public List<String> getDatasources() throws Exception {
        Map<String, Object> params = createParams();
        Map<String, DataSource> datasourceMap = (Map<String, DataSource>) params.get(DATASOURCES);
        return new ArrayList<>(datasourceMap.keySet());
    }

    public Consumer<String> applyThreadLogAppender(Consumer<String> consumer) throws Exception {
        initHolder();
        Object executor = executorHolder.get();
        Method method = applyThreadLogAppenderMethodHolder.get();
        if (method == null) {
            throw new OpsException("not found method:" + METHOD_APPLY_THREAD_LOG_APPENDER);
        }
        Object ret = method.invoke(executor, consumer);
        return (Consumer<String>) ret;
    }

    public void debugThread(Boolean enable) throws Exception {
        initHolder();
        Object executor = executorHolder.get();
        Method method = debugThreadMethodHolder.get();
        if (method == null) {
            throw new OpsException("not found method:" + METHOD_DEBUG_THREAD);
        }
        method.invoke(executor, enable);
    }

    public Map trimContextParams(Map params) {
        if (params == null) {
            return params;
        }
        String[] trimKeys = {
                "lock",
                "executorLock",
                "jvmLock",

                "context",
                "env",
                "beans",

                "datasources",

                "trace",

                "executor",

                "lru",
                "executorLru",
                "staticLru",

                "connections",
                "metas",

                "_vm",

                "listeners"
        };
        for (String key : trimKeys) {
            params.remove(key);
        }
        if (!params.isEmpty()) {
            trimUnSerializeValues(params);
        }
        Object global = params.get("global");
        if (global != null && global instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) global;
            trimUnSerializeValues(map);
        }
        Set keys = params.keySet();
        for (Object key : keys) {
            Object val = params.get(key);
            if (val instanceof Map) {
                trimContextParams((Map) val);
            }
        }
        return params;
    }

    public void trimUnSerializeValues(Map map) {
        ArrayList<?> keys = new ArrayList<>(map.keySet());
        for (Object key : keys) {
            Object value = map.get(key);
            if (value == null) {
                continue;
            }
            if (value instanceof Map) {
                trimContextParams((Map) value);
            }
            String name = value.getClass().getName();
            if (name.contains("$$EnhancerBySpring")) {
                map.remove(key);
            }
            if (value instanceof InputStream
                    || value instanceof OutputStream
                    || value instanceof Reader
                    || value instanceof Writer) {
                map.remove(key);
            }

        }
    }

}
