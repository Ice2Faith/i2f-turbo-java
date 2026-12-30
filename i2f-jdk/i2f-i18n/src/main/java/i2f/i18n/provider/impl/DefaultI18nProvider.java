package i2f.i18n.provider.impl;

import i2f.i18n.I18n;
import i2f.i18n.data.I18nItem;
import i2f.i18n.parser.I18nParser;
import i2f.i18n.parser.impl.JsonI18nParser;
import i2f.i18n.parser.impl.PropertiesI18nParser;
import i2f.i18n.parser.impl.XmlI18nParser;
import i2f.i18n.provider.I18nProvider;
import i2f.i18n.util.I18nUtil;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.InputStream;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 按照规则从默认的i18n配置文件中加载i18n配置
 * 并提供读取i18n配置的get方法
 * 默认加载的文件列表请查看DefaultI18nProvider.DEFAULT_FILE_NAMES中的内容
 * 例如：i18n/i18n-%s.properties
 * 则表示从%s为占位符的语言的i18n配置文件
 * 例如语言为zh-CN
 * 则对应的加载文件为：i18n/i18n-zh-CN.properties
 * get获取值的查找顺序为：传入参数.lang>I18n.getThreadLang()>I18n.DEFAULT_LANG
 * 也就是：传入lang>线程lang>全局默认lang
 * 所以，默认情况下
 * 传入lang>线程lang>default
 * 所以，你可以不传入lang
 * 同时，你可以使用I18n.setThreadLang()来设置线程lang
 * 如果你使用在web项目中，则可以摘过滤器获取客户端的lang来设置线程lang以实现多语言支持
 *
 * @author Ice2Faith
 * @date 2024/9/28 15:25
 */
@Data
@NoArgsConstructor
public class DefaultI18nProvider implements I18nProvider {

    public static final String[] DEFAULT_SUFFIXES = {
            ".properties",
            ".xml",
            ".json",
            ".jsonc"
    };
    public static final String[] DEFAULT_FILE_NAMES = I18nUtil.cartesianProduct(
            Arrays.asList(
                    Arrays.asList(I18nUtil.DEFAULT_TYPES),
                    Arrays.asList(I18nUtil.DEFAULT_DIRECTORIES),
                    Arrays.asList(I18nUtil.DEFAULT_FILENAMES),
                    Collections.singletonList("-%s"),
                    Arrays.asList(DEFAULT_SUFFIXES)
            )
    ).toArray(new String[0]);
    protected CopyOnWriteArrayList<String> fileNames = new CopyOnWriteArrayList<>(Arrays.asList(DEFAULT_FILE_NAMES));
    protected ConcurrentHashMap<String, ConcurrentHashMap<String, String>> cacheMap = new ConcurrentHashMap<>();


    public Map<String, String> getLangMap(String lang) {
        if (lang == null) {
            lang = I18n.getThreadLang();
        }
        if (lang == null) {
            lang = I18n.DEFAULT_LANG;
        }
        Map<String, String> map = cacheMap.get(lang);
        if (map != null) {
            return map;
        }
        loadLangMap(lang);
        map = cacheMap.get(lang);
        if (map == null) {
            map = cacheMap.get(I18n.DEFAULT_LANG);
        }
        return map;
    }


    public void loadLangMap(String lang) {
        if (lang == null) {
            return;
        }
        synchronized (String.valueOf(Math.abs(lang.hashCode()) % 32).intern()) {
            List<I18nItem> items = new ArrayList<>();
            ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
            for (String fileName : fileNames) {
                boolean isClasspath = true;
                int idx = fileName.indexOf(":");
                if (idx >= 0) {
                    String prefix = fileName.substring(0, idx);
                    fileName = fileName.substring(idx + 1);
                    if ("classpath".equalsIgnoreCase(prefix)
                            || "classpath*".equalsIgnoreCase(prefix)) {
                        isClasspath = true;
                    } else if ("file".equalsIgnoreCase(prefix)) {
                        isClasspath = false;
                    } else {
                        continue;
                    }
                }
                fileName = String.format(fileName, lang);
                String suffix = ".properties";
                idx = fileName.lastIndexOf(".");
                if (idx >= 0) {
                    suffix = fileName.substring(idx).toLowerCase();
                }
                if (!Arrays.asList(DEFAULT_SUFFIXES).contains(suffix)) {
                    continue;
                }
                List<InputStream> inputs = new ArrayList<>();
                List<String> searchNames = Collections.singletonList(fileName);
                if (I18n.DEFAULT_LANG.equals(lang)) {
                    searchNames = Arrays.asList(fileName, fileName.replace("-" + I18n.DEFAULT_LANG, ""));
                }
                for (String searchName : searchNames) {
                    if (isClasspath) {
                        I18nUtil.getClasspathInputStreams(inputs, searchName, classLoader, false);
                    } else {
                        I18nUtil.getFileInputStream(inputs, searchName);
                    }
                }
                for (InputStream input : inputs) {
                    try {
                        if (".properties".equals(suffix)) {
                            I18nParser parser = new PropertiesI18nParser(lang, input);
                            Collection<I18nItem> list = parser.parse();
                            items.addAll(list);
                        } else if (".xml".equals(suffix)) {
                            I18nParser parser = new XmlI18nParser(lang, input);
                            Collection<I18nItem> list = parser.parse();
                            items.addAll(list);
                        } else if (".json".equals(suffix)
                                || ".jsonc".equals(suffix)) {
                            I18nParser parser = new JsonI18nParser(lang, input);
                            Collection<I18nItem> list = parser.parse();
                            items.addAll(list);
                        }
                    } catch (Exception e) {

                    }
                }
            }

            for (I18nItem item : items) {
                String itemLang = item.getLang();
                String itemName = item.getName();
                String itemValue = item.getValue();
                if (itemName == null) {
                    continue;
                }
                if (itemValue == null) {
                    continue;
                }
                if (itemLang == null) {
                    itemLang = lang;
                }
                ConcurrentHashMap<String, String> langMap = cacheMap.computeIfAbsent(itemLang, (langKey) -> {
                    return new ConcurrentHashMap<>();
                });
                langMap.computeIfAbsent(itemName, (nameKey) -> itemValue);
            }
            cacheMap.computeIfAbsent(lang, (langKey) -> {
                return new ConcurrentHashMap<>();
            });
        }
    }

    @Override
    public String get(String lang, String name) {
        if (name == null) {
            return null;
        }
        Map<String, String> langMap = getLangMap(lang);
        if (langMap != null) {
            String ret = langMap.get(name);
            if (ret != null) {
                return ret;
            }
        }
        langMap = getLangMap(I18n.DEFAULT_LANG);
        if (langMap != null) {
            String ret = langMap.get(name);
            if (ret != null) {
                return ret;
            }
        }
        return null;
    }
}
