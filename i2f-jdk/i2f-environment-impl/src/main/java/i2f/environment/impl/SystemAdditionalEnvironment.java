package i2f.environment.impl;

import i2f.environment.std.IEnvironment;
import i2f.environment.std.IWritableEnvironment;
import i2f.jvm.JvmUtil;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.management.CompilationMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.RuntimeMXBean;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author Ice2Faith
 * @date 2024/8/9 8:50
 * @desc 提供一个默认的环境
 * 将
 * System.getProperty
 * System.getenv
 * 启动参数中的 -D 参数
 * 启动命令参数中的 -- 参数
 * env.path 这个 System.getProperty 指定的 env.properties/env.json/env.jsonc 属性
 * 都作为环境，并且为每个实例，额外提供一个可覆盖的 map
 * ---------------------------------------------
 * 注意，env.path 指定的是 env.properties
 * 实际运行的时候，会尝试后缀为 .jsonc/.json 的json配置文件
 * json 配置使用宽松规则：支持注释，支持键名不加引号，字符串可单引号也可双引号，允许末尾逗号
 * 因此，你可以使用 env.path 指定特定的路径或者特定的名称
 */
public class SystemAdditionalEnvironment implements IWritableEnvironment {
    public static final SystemAdditionalEnvironment INSTANCE = new SystemAdditionalEnvironment();

    public static final String RUNTIME_BOOT_CLASS_PATH = "runtime.boot.class.path";
    public static final String RUNTIME_CLASS_PATH = "runtime.class.path";
    public static final String RUNTIME_INPUT_ARGUMENTS = "runtime.input.arguments";
    public static final String RUNTIME_LIBRARY_PATH = "runtime.library.path";
    public static final String RUNTIME_PID = "runtime.pid";
    public static final String RUNTIME_START_TIME = "runtime.start.time";
    public static final String RUNTIME_VM_NAME = "runtime.vm.name";
    public static final String RUNTIME_VM_VENDOR = "runtime.vm.vendor";
    public static final String RUNTIME_VM_VERSION = "runtime.vm.version";
    public static final String COMPILATION_TOTAL_COMPILATION_TIME = "compilation.total.compilation.time";
    public static final String COMPILATION_NAME = "compilation.name";
    public static final String OPERATING_SYSTEM_ARCH = "operating.system.arch";
    public static final String OPERATING_SYSTEM_AVAILABLE_PROCESSORS = "operating.system.available.processors";
    public static final String OPERATING_SYSTEM_NAME = "operating.system.name";
    public static final String OPERATING_SYSTEM_VERSION = "operating.system.version";
    protected static final Map<String, String> unmodifiedMap;
    protected static final List<IEnvironment> unmodifiedMapEnv;

    public static final String ENV_PATH_PROP = "env.path";
    public static final String DEFAULT_ENV_PATH = "env.properties";

    static {
        RuntimeMXBean runtimeMXBean = ManagementFactory.getRuntimeMXBean();
        Map<String, String> map = new HashMap<>();
        try {
            map.put(RUNTIME_BOOT_CLASS_PATH, runtimeMXBean.getBootClassPath());
        } catch (Exception e) {

        }
        map.put(RUNTIME_CLASS_PATH, runtimeMXBean.getClassPath());
        StringJoiner joiner = new StringJoiner("\n");
        List<String> arguments = runtimeMXBean.getInputArguments();
        for (String argument : arguments) {
            joiner.add(argument);
        }
        map.put(RUNTIME_INPUT_ARGUMENTS, joiner.toString());
        map.put(RUNTIME_LIBRARY_PATH, runtimeMXBean.getLibraryPath());
        map.put(RUNTIME_PID, String.valueOf(JvmUtil.getPid()));
        map.put(RUNTIME_START_TIME, String.valueOf(runtimeMXBean.getStartTime()));
        map.put(RUNTIME_VM_NAME, runtimeMXBean.getVmName());
        map.put(RUNTIME_VM_VENDOR, runtimeMXBean.getVmVendor());
        map.put(RUNTIME_VM_VERSION, runtimeMXBean.getVmVersion());

        CompilationMXBean compilationMXBean = ManagementFactory.getCompilationMXBean();
        map.put(COMPILATION_TOTAL_COMPILATION_TIME, String.valueOf(compilationMXBean.getTotalCompilationTime()));
        map.put(COMPILATION_NAME, compilationMXBean.getName());

        OperatingSystemMXBean operatingSystemMXBean = ManagementFactory.getOperatingSystemMXBean();
        map.put(OPERATING_SYSTEM_ARCH, operatingSystemMXBean.getArch());
        map.put(OPERATING_SYSTEM_AVAILABLE_PROCESSORS, String.valueOf(operatingSystemMXBean.getAvailableProcessors()));
        map.put(OPERATING_SYSTEM_VERSION, operatingSystemMXBean.getVersion());
        map.put(OPERATING_SYSTEM_NAME, operatingSystemMXBean.getName());

        Properties properties = null;

        properties = getInputArgumentsProperties();
        if (properties != null) {
            Set<String> names = properties.stringPropertyNames();
            for (String name : names) {
                String prop = properties.getProperty(name);
                map.put(name, prop);
            }
        }

        String envName = null;
        if (envName == null || envName.isEmpty()) {
            envName = System.getProperty(ENV_PATH_PROP);
        }
        if (envName == null || envName.isEmpty()) {
            envName = map.get(ENV_PATH_PROP);
        }
        if (envName == null || envName.isEmpty()) {
            envName = DEFAULT_ENV_PATH;
        }

        properties = getEnvFileProperties(envName);
        if (properties != null) {
            Set<String> names = properties.stringPropertyNames();
            for (String name : names) {
                String prop = properties.getProperty(name);
                map.put(name, prop);
            }
        }

        List<IEnvironment> envList = new ArrayList<>();

        ServiceLoader<IEnvironmentProvider> spiEnvList = ServiceLoader.load(IEnvironmentProvider.class);
        for (IEnvironmentProvider provider : spiEnvList) {
            IEnvironment env = provider.get();
            if (env != null) {
                envList.add(env);
            }
        }

        ObjectEnvironment env = getEnvJsonFile(envName);
        if (env != null) {
            envList.add(env);
        }

        unmodifiedMapEnv = Collections.unmodifiableList(envList);
        unmodifiedMap = Collections.unmodifiableMap(map);
    }

    public static Properties getInputArgumentsProperties() {
        Properties argsProps = new Properties();
        List<String> inputArguments = ManagementFactory.getRuntimeMXBean().getInputArguments();
        for (String argument : inputArguments) {
            if (argument.startsWith("-D")) {
                argument = argument.substring(2);
            } else if (argument.startsWith("--")) {
                argument = argument.substring(2);
            }
            if (!argument.contains("=")) {
                continue;
            }
            String[] arr = argument.split("=", 2);
            if (arr.length == 1) {
                argsProps.put(arr[0].trim(), "");
            } else {
                argsProps.put(arr[0].trim(), arr[1].trim());
            }
        }
        return argsProps;
    }

    public static Properties getEnvFileProperties(String envName) {
        Properties properties = new Properties();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = SystemAdditionalEnvironment.class.getClassLoader();
        }
        try {
            InputStream is = loader.getResourceAsStream(envName);
            if (is != null) {
                properties.load(is);
            }
        } catch (IOException e) {
            e.printStackTrace();
        }

        return properties;
    }

    public static ObjectEnvironment getEnvJsonFile(String envName) {
        int idx = envName.lastIndexOf(".");
        String name = envName.substring(0, idx);
        String[] findNames = {
                name + ".jsonc",
                name + ".json"
        };
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = SystemAdditionalEnvironment.class.getClassLoader();
        }
        for (String findName : findNames) {
            try {
                InputStream is = loader.getResourceAsStream(findName);
                if (is != null) {
                    ObjectEnvironment env = ObjectEnvironment.fromJson(new InputStreamReader(is, StandardCharsets.UTF_8));
                    return env;
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        return null;
    }

    protected ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();

    @Override
    public void setProperty(String name, String value) {
        if (name == null) {
            return;
        }
        if (value != null) {
            map.put(name, value);
            System.setProperty(name, value);
        } else {
            map.remove(name);
        }
    }

    @Override
    public String getProperty(String name) {
        boolean hasEmptyValue = false;
        if (name == null) {
            return null;
        }
        String ret = map.get(name);
        hasEmptyValue = (hasEmptyValue || ret != null);
        if (ret != null && !ret.isEmpty()) {
            return ret;
        }
        ret = System.getProperty(name);
        hasEmptyValue = (hasEmptyValue || ret != null);
        if (ret != null && !ret.isEmpty()) {
            return ret;
        }
        ret = System.getenv(name);
        hasEmptyValue = (hasEmptyValue || ret != null);
        if (ret != null && !ret.isEmpty()) {
            return ret;
        }
        ret = unmodifiedMap.get(name);
        hasEmptyValue = (hasEmptyValue || ret != null);
        if (ret != null && !ret.isEmpty()) {
            return ret;
        }
        for (IEnvironment env : unmodifiedMapEnv) {
            ret = env.getProperty(name);
            hasEmptyValue = (hasEmptyValue || ret != null);
            if (ret != null && !ret.isEmpty()) {
                return ret;
            }
        }
        if (name != null) {
            String env = name;
            env = env.replace("-", "");
            env = env.replace(".", "_");
            ret = System.getenv(env.toUpperCase());
            hasEmptyValue = (hasEmptyValue || ret != null);
            if (ret != null && !ret.isEmpty()) {
                return ret;
            }
        }
        if (name != null) {
            String env = name;
            env = env.replace("-", "_");
            env = env.replace(".", "_");
            ret = System.getenv(env.toUpperCase());
            hasEmptyValue = (hasEmptyValue || ret != null);
            if (ret != null && !ret.isEmpty()) {
                return ret;
            }
        }
        return hasEmptyValue ? "" : null;
    }

    @Override
    public List<String> getPropertyNames() {
        Set<String> ret = new LinkedHashSet<>();
        ret.addAll(map.keySet());

        ret.addAll(unmodifiedMap.keySet());

        for (IEnvironment env : unmodifiedMapEnv) {
            ret.addAll(env.getPropertyNames());
        }

        Map<String, String> envMap = System.getenv();
        ret.addAll(envMap.keySet());

        Properties properties = System.getProperties();
        Set<String> names = properties.stringPropertyNames();
        ret.addAll(names);

        return new ArrayList<>(ret);
    }
}
