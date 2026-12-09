package i2f.std.consts;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Properties;
import java.util.ServiceLoader;

/**
 * @author Ice2Faith
 * @date 2026/12/1 15:28
 * @desc
 */
public class StdEnvironment {

    public static final String PROPS_ENV_PATH = "std.env.path";
    public static final String DEFAULT_ENV_PATH = "std.env.properties";
    private static final Properties inputArgsProps;
    private static final Properties props;

    static {
        String classResource = System.getProperty(PROPS_ENV_PATH, DEFAULT_ENV_PATH);
        if (classResource == null || classResource.isEmpty()) {
            classResource = DEFAULT_ENV_PATH;
        }
        Properties properties = new Properties();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = StdEnvironment.class.getClassLoader();
        }
        InputStream is = null;
        try {
            is = loader.getResourceAsStream(classResource);
            if (is != null) {
                properties.load(is);
            }
        } catch (IOException e) {
            // ignore
        } finally {
            if (is != null) {
                try {
                    is.close();
                } catch (IOException e) {
                    // ignore
                }
            }
        }

        props = properties;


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

        inputArgsProps = argsProps;
    }

    public static String getProperty(String prop) {
        return getProperty(prop, null);
    }

    public static String getProperty(String prop, String defVal) {
        if (prop == null) {
            return defVal;
        }
        String str = trimedNotNullString(System.getProperty(prop));
        if (str.isEmpty()) {
            str = trimedNotNullString(inputArgsProps.getProperty(prop));
        }
        if (str.isEmpty()) {
            str = trimedNotNullString(System.getenv(prop.toUpperCase()));
        }
        if (str.isEmpty()) {
            String env = prop;
            env = env.replace("-", "");
            env = env.replace(".", "_");
            str = trimedNotNullString(System.getenv(env.toUpperCase()));
        }
        if (str.isEmpty()) {
            String env = prop;
            env = env.replace("-", "_");
            env = env.replace(".", "_");
            str = trimedNotNullString(System.getenv(env.toUpperCase()));
        }
        if (str.isEmpty()) {
            str = trimedNotNullString(props.getProperty(prop));
        }
        if (str.isEmpty()) {
            ServiceLoader<StdPropertyResolver> list = ServiceLoader.load(StdPropertyResolver.class);
            for (StdPropertyResolver resolver : list) {
                if (resolver == null) {
                    continue;
                }
                str = trimedNotNullString(props.getProperty(prop));
                if (!str.isEmpty()) {
                    break;
                }
            }
        }
        if (str.isEmpty()) {
            return defVal;
        }
        return str;
    }

    public static int getInteger(String prop, int defVal) {
        try {
            String val = getProperty(prop, null);
            if (val == null) {
                return defVal;
            }
            val = val.trim();
            if (val.isEmpty()) {
                return defVal;
            }
            return Integer.parseInt(val);
        } catch (Exception e) {
            return defVal;
        }
    }

    public static long getLong(String prop, long defVal) {
        try {
            String val = getProperty(prop, null);
            if (val == null) {
                return defVal;
            }
            val = val.trim();
            if (val.isEmpty()) {
                return defVal;
            }
            return Long.parseLong(val);
        } catch (Exception e) {
            return defVal;
        }
    }

    public static double getDouble(String prop, double defVal) {
        try {
            String val = getProperty(prop, null);
            if (val == null) {
                return defVal;
            }
            val = val.trim();
            if (val.isEmpty()) {
                return defVal;
            }
            return Double.parseDouble(val);
        } catch (Exception e) {
            return defVal;
        }
    }

    public static boolean getBoolean(String prop, boolean defVal) {
        try {
            String val = getProperty(prop, null);
            if (val == null) {
                return defVal;
            }
            val = val.trim();
            if (val.isEmpty()) {
                return defVal;
            }
            return Boolean.parseBoolean(val.toLowerCase());
        } catch (Exception e) {
            return defVal;
        }
    }

    public static String trimedNotNullString(String str) {
        if (str == null) {
            return "";
        }
        return str.trim();
    }
}
