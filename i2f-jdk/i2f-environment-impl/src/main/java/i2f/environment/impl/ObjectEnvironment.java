package i2f.environment.impl;

import i2f.environment.std.IEnvironment;
import i2f.io.stream.StreamUtil;
import i2f.reflect.ObjectRouteResolver;
import i2f.reflect.vistor.Visitor;
import i2f.serialize.str.json.impl.Json2Serializer;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/12/23 10:37
 * @desc
 */
@Data
@NoArgsConstructor
public class ObjectEnvironment implements IEnvironment {
    protected String prefix;
    protected Object target;

    public ObjectEnvironment(Object target) {
        this(null, target);
    }

    public ObjectEnvironment(String prefix, Object target) {
        this.prefix = prefix;
        this.target = target;
    }

    public static ObjectEnvironment from(Object target) {
        return new ObjectEnvironment(target);
    }

    public static ObjectEnvironment from(String prefix, Object target) {
        return new ObjectEnvironment(prefix, target);
    }

    public static ObjectEnvironment fromJson(String json) {
        Object target = new Json2Serializer().deserialize(json);
        return from(target);
    }

    public static ObjectEnvironment fromJson(Reader reader) throws IOException {
        String json = StreamUtil.readString(reader, true);
        return fromJson(json);
    }

    public static ObjectEnvironment fromJson(File file) throws IOException {
        FileReader reader = new FileReader(file);
        return fromJson(reader);
    }

    protected String wrapPrefix(String name) {
        if (prefix == null || prefix.isEmpty()) {
            return name;
        }
        return prefix + "." + name;
    }

    public String unwarpPrefix(String name) {
        if (prefix == null || prefix.isEmpty()) {
            return name;
        }
        String starts = prefix + ".";
        if (name.startsWith(starts)) {
            name = name.substring(starts.length());
        }
        return name;
    }

    @Override
    public String getProperty(String name) {
        try {
            name = unwarpPrefix(name);
            Visitor visitor = Visitor.visit(name, target);
            Object val = visitor.get();
            return val == null ? null : String.valueOf(val);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public List<String> getPropertyNames() {
        Map<String, Object> routeMap = ObjectRouteResolver.toRouteMap(target);
        return new ArrayList<>(routeMap.keySet());
    }

    public Map<String, Object> getAllProperties() {
        return ObjectRouteResolver.toRouteMap(target);
    }
}
