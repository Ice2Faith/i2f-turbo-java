package i2f.i18n.parser.impl;

import i2f.i18n.data.I18nItem;
import i2f.i18n.parser.I18nParser;
import i2f.io.stream.StreamUtil;
import i2f.reflect.ObjectRouteResolver;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/12/30 9:24
 * @desc
 */
public class JsonI18nParser implements I18nParser {
    protected String lang;
    protected String json;
    protected IJsonSerializer serializer = new Json2Serializer();

    public JsonI18nParser(String lang, String json) {
        this.lang = lang;
        this.json = json;
    }

    public JsonI18nParser(String lang, InputStream is) throws IOException {
        this(lang, StreamUtil.readString(is, true));
    }

    public JsonI18nParser(String lang, File file) throws IOException {
        this(lang, StreamUtil.readString(file));
    }

    public JsonI18nParser(String lang, URL url) throws IOException {
        this(lang, StreamUtil.readString(url));
    }

    @Override
    public Collection<I18nItem> parse() {
        List<I18nItem> ret = new ArrayList<>();
        Map<String, Object> map = serializer.deserializeAsMap(json);
        Map<String, Object> routeMap = ObjectRouteResolver.toRouteMap(map);
        for (Map.Entry<String, Object> entry : routeMap.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            I18nItem item = new I18nItem(lang, entry.getKey(), String.valueOf(entry.getValue()));
            ret.add(item);
        }
        return ret;
    }
}
