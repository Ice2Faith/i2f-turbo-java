package i2f.i18n.bundle;

import java.util.Locale;
import java.util.MissingResourceException;
import java.util.Objects;
import java.util.ResourceBundle;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author Ice2Faith
 * @date 2026/12/29 8:47
 * @desc
 */
public class BundleI18n {
    public static final String DEFAULT_BASE_NAME = "i18n.message";
    protected static final ConcurrentHashMap<String, BundleI18n> holder = new ConcurrentHashMap<>();

    protected ResourceBundle bundle;

    protected BundleI18n(ResourceBundle bundle) {
        Objects.requireNonNull(bundle, "bundle cannot be null");
        this.bundle = bundle;
    }

    protected BundleI18n(String baseName) {
        this(baseName, Locale.getDefault());
    }

    /**
     * baseName 资源所在的全限定名
     * 如果资源所在的 classpath 为 i18n/message.properties
     * 则 baseName 为 i18n.message
     *
     * @param baseName 资源全限定名
     * @param loc      地区
     */
    protected BundleI18n(String baseName, Locale loc) {
        ClassLoader[] loaders = {
                Thread.currentThread().getContextClassLoader(),
                BundleI18n.class.getClassLoader()
        };
        Locale[] locales = {
                loc,
                Locale.US,
                Locale.ROOT
        };

        for (Locale locale : locales) {
            if (locale == null) {
                continue;
            }
            for (ClassLoader loader : loaders) {
                if (loader == null) {
                    continue;
                }
                try {
                    bundle = ResourceBundle.getBundle(baseName, locale, loader);
                    if (bundle != null) {
                        break;
                    }
                } catch (MissingResourceException e) {
                    // ignore
                }
            }
            if (bundle != null) {
                break;
            }
        }

        if (bundle == null) {
            throw new MissingResourceException("bundle not found: " + baseName, "", null);
        }
    }

    public String get(String key) {
        if (key == null) {
            return null;
        }
        try {
            return bundle.getString(key);
        } catch (MissingResourceException e) {
            return null;
        }
    }

    public static String getDefault(String key) {
        return getInstance(Locale.getDefault()).get(key);
    }

    public static String getDefault(Locale loc, String key) {
        return getInstance(loc).get(key);
    }

    public static BundleI18n getInstance() {
        return getInstance(DEFAULT_BASE_NAME, Locale.getDefault());
    }

    public static BundleI18n getInstance(Locale loc) {
        return getInstance(DEFAULT_BASE_NAME, loc);
    }

    public static BundleI18n getInstance(ResourceBundle bundle) {
        return new BundleI18n(bundle);
    }

    public static BundleI18n getInstance(String baseName) {
        return getInstance(baseName, Locale.getDefault());
    }

    public static BundleI18n getInstance(String baseName, Locale loc) {
        baseName = normalizeBaseName(baseName);

        String key = baseName + "_" + loc;
        BundleI18n ret = holder.get(key);
        if (ret != null) {
            return ret;
        }
        synchronized (holder) {
            ret = holder.get(key);
            if (ret != null) {
                return ret;
            }
            ret = new BundleI18n(baseName, loc);
            holder.put(key, ret);
        }
        return ret;
    }

    public static String normalizeBaseName(String baseName) {
        if (baseName == null || baseName.isEmpty()) {
            return null;
        }
        baseName = baseName.replace("\\", "/");
        baseName = baseName.replace("/", ".");
        while (baseName.startsWith(".")) {
            baseName = baseName.substring(1);
        }
        while (baseName.endsWith(".properties")) {
            baseName = baseName.substring(0, baseName.length() - ".properties".length());
        }
        return baseName;
    }
}
