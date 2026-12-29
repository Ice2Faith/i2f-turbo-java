package i2f.serialize.str.json.impl;

import i2f.check.Predicates;
import i2f.reflect.ReflectResolver;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Data
@NoArgsConstructor
public class JsonGenerator implements Cloneable {
    public static final JsonGenerator INSTANCE = new JsonGenerator();
    public static final JsonGenerator INSTANCE_WITHOUT_NULL = createWithoutNull();

    protected boolean nullExclude = false;
    protected boolean jumpError = false;
    protected boolean includeTransient = false;
    protected boolean pretty = false;
    protected boolean ordered = false;
    protected Predicate<Field> fieldSerializeFilter;
    protected Function<Field, String> fieldNameExtractor;
    protected String sep = ",";
    protected String quote = "\"";
    protected String null2 = "null";
    protected String datetimePattern = "yyyy-MM-dd HH:mm:ss.SSS";
    protected String datePattern = "yyyy-MM-dd";
    protected String timePattern = "HH:mm:ss";
    protected ThreadLocal<SimpleDateFormat> fmtDatetime = ThreadLocal.withInitial(() -> new SimpleDateFormat(datetimePattern));
    protected ThreadLocal<DateTimeFormatter> formatterDatetime = ThreadLocal.withInitial(() -> DateTimeFormatter.ofPattern(datetimePattern));
    protected ThreadLocal<DateTimeFormatter> formatterDate = ThreadLocal.withInitial(() -> DateTimeFormatter.ofPattern(datePattern));
    protected ThreadLocal<DateTimeFormatter> formatterTime = ThreadLocal.withInitial(() -> DateTimeFormatter.ofPattern(timePattern));

    public static JsonGenerator createWithoutNull() {
        JsonGenerator ret = new JsonGenerator();
        ret.setNullExclude(true);
        return ret;
    }

    public String toJson(Object obj) {
        IdentityHashMap<Object, Boolean> stackMap = new IdentityHashMap<>();
        return toJson(obj, 0, stackMap);
    }

    protected String toJson(Object obj, int level, IdentityHashMap<Object, Boolean> stackMap) {
        if (Predicates.isNull(obj)) {
            return whenNull(obj);
        }
        if (obj instanceof Boolean) {
            return whenBoolean((Boolean) obj);
        }
        if (obj instanceof CharSequence) {
            return whenString((CharSequence) obj);
        }
        if (obj instanceof Character) {
            char ch = (Character) obj;
            return whenString(ch + "");
        }
        if (obj instanceof Number) {
            return whenNumber((Number) obj);
        }
        if (obj instanceof Date) {
            return whenDate((Date) obj);
        }
        if (obj instanceof LocalDateTime) {
            return whenDate((LocalDateTime) obj);
        }
        if (obj instanceof LocalDate) {
            return whenDate((LocalDate) obj);
        }
        if (obj instanceof LocalTime) {
            return whenDate((LocalTime) obj);
        }
        if (obj.getClass().isEnum()) {
            return whenEnum((Enum) obj);
        }
        if (obj.getClass().isArray()) {
            return whenArray(obj, level, stackMap);
        }
        if (obj instanceof Map) {
            return whenMap((Map) obj, level, stackMap);
        }
        if (obj instanceof Iterable) {
            Iterable<?> iterable = (Iterable<?>) obj;
            return whenCollection(iterable.iterator(), level, stackMap);
        }
        if (obj instanceof Iterator) {
            return whenCollection((Iterator) obj, level, stackMap);
        }
        if (obj instanceof Enumeration) {
            Enumeration<?> enumeration = (Enumeration<?>) obj;
            Iterator iterator = new Iterator<Object>() {

                @Override
                public boolean hasNext() {
                    return enumeration.hasMoreElements();
                }

                @Override
                public Object next() {
                    return enumeration.nextElement();
                }
            };
            return whenCollection(iterator, level, stackMap);
        }
        if (obj instanceof Stream) {
            Stream<?> stream = (Stream<?>) obj;
            return whenCollection(stream.iterator(), level, stackMap);
        }
        return whenBean(obj, level, stackMap);
    }

    protected String whenEnum(Enum obj) {
        return quote + obj.name() + quote;
    }

    protected String whenNull(Object obj) {
        return null2;
    }

    protected String whenBoolean(Boolean obj) {
        return String.valueOf(obj);
    }

    protected String whenString(CharSequence str) {
        StringBuffer buffer = new StringBuffer();
        buffer.append(quote);
        char[] bufs = String.valueOf(str).toCharArray();
        for (char ch : bufs) {
            if (ch == '\"') {
                buffer.append("\\\"");
            } else if (ch == '\\') {
                buffer.append("\\\\");
            } else if (ch == '\b') {
                buffer.append("\\b");
            } else if (ch == '\f') {
                buffer.append("\\f");
            } else if (ch == '\n') {
                buffer.append("\\n");
            } else if (ch == '\r') {
                buffer.append("\\r");
            } else if (ch == '\t') {
                buffer.append("\\t");
            } else if (Predicates.isCh(ch)) {
                buffer.append(ch);
            } else {
                buffer.append(ch);
            }
        }
        buffer.append(quote);
        return buffer.toString();
    }

    protected String whenNumber(Number num) {
        return num.toString();
    }

    protected String whenDate(Date date) {
        return quote + fmtDatetime.get().format(date) + quote;
    }

    protected String whenDate(LocalDateTime date) {
        return quote + formatterDatetime.get().format(date) + quote;
    }

    protected String whenDate(LocalDate date) {
        return quote + formatterDate.get().format(date) + quote;
    }

    protected String whenDate(LocalTime date) {
        return quote + formatterTime.get().format(date) + quote;
    }

    protected String whenCollection(Iterator col, int level, IdentityHashMap<Object, Boolean> stackMap) {
        if (stackMap.containsKey(col)) {
            if (!jumpError) {
                throw new IllegalStateException("to json circle dependency");
            }
        }
        stackMap.put(col, Boolean.TRUE);
        StringBuffer buffer = new StringBuffer();
        buffer.append("[");
        appendPrettyNewline(buffer);
        if (Predicates.nonNull(col)) {
            boolean isFirst = true;
            while (col.hasNext()) {
                Object item = col.next();
                if (nullExclude && Predicates.isNull(item)) {
                    continue;
                }
                try {
                    if (!isFirst) {
                        trimPrettyNewlineTail(buffer);
                        buffer.append(sep);
                        appendPrettyNewline(buffer);
                    }
                    appendPrettyPrefix(buffer, level + 1);
                    buffer.append(toJson(item, level + 1, stackMap));
                    isFirst = false;
                } catch (Exception e) {
                    if (!jumpError) {
                        throw new IllegalStateException(e.getMessage(), e);
                    }
                }
            }
        }
        trimPrettyNewlineTail(buffer);
        appendPrettyNewline(buffer);
        appendPrettyPrefix(buffer, level);
        buffer.append("]");
        appendPrettyNewline(buffer);
        stackMap.remove(col);
        return buffer.toString();
    }

    protected String whenArray(Object arr, int level, IdentityHashMap<Object, Boolean> stackMap) {
        if (Predicates.nonNull(arr) && !Predicates.isArrayType(arr)) {
            return toJson(arr, level, stackMap);
        }
        if (stackMap.containsKey(arr)) {
            if (!jumpError) {
                throw new IllegalStateException("to json circle dependency");
            }
        }
        stackMap.put(arr, Boolean.TRUE);
        StringBuffer buffer = new StringBuffer();
        buffer.append("[");
        appendPrettyNewline(buffer);
        if (Predicates.nonNull(arr)) {
            int len = Array.getLength(arr);
            boolean isFirst = true;
            for (int i = 0; i < len; i++) {
                Object val = Array.get(arr, i);
                if (nullExclude && Predicates.isNull(val)) {
                    continue;
                }
                try {
                    if (!isFirst) {
                        trimPrettyNewlineTail(buffer);
                        buffer.append(sep);
                        appendPrettyNewline(buffer);
                    }
                    appendPrettyPrefix(buffer, level + 1);
                    buffer.append(toJson(val, level + 1, stackMap));
                    isFirst = false;
                } catch (Exception e) {
                    if (!jumpError) {
                        throw new IllegalStateException(e.getMessage(), e);
                    }
                }
            }
        }
        trimPrettyNewlineTail(buffer);
        appendPrettyNewline(buffer);
        appendPrettyPrefix(buffer, level);
        buffer.append("]");
        appendPrettyNewline(buffer);
        stackMap.remove(arr);
        return buffer.toString();
    }

    protected String whenMap(Map map, int level, IdentityHashMap<Object, Boolean> stackMap) {
        if (stackMap.containsKey(map)) {
            if (!jumpError) {
                throw new IllegalStateException("to json circle dependency");
            }
        }
        stackMap.put(map, Boolean.TRUE);
        StringBuffer buffer = new StringBuffer();
        buffer.append("{");
        appendPrettyNewline(buffer);
        if (Predicates.nonNull(map)) {
            boolean isFirst = true;
            Collection<Object> keys = map.keySet();
            if (ordered) {
                List<Map.Entry<String, Object>> keyList = new ArrayList<>();
                for (Object item : map.keySet()) {
                    keyList.add(new AbstractMap.SimpleEntry<>(String.valueOf(item), item));
                }
                keyList.sort(Comparator.comparing(Map.Entry::getKey));
                keys = keyList.stream()
                        .map(Map.Entry::getValue)
                        .collect(Collectors.toList());
            }
            for (Object item : keys) {
                Object val = map.get(item);
                if (nullExclude && Predicates.isNull(val)) {
                    continue;
                }
                try {
                    if (!isFirst) {
                        trimPrettyNewlineTail(buffer);
                        buffer.append(sep);
                        appendPrettyNewline(buffer);
                    }
                    appendPrettyPrefix(buffer, level + 1);
                    buffer.append(quote).append(item).append(quote).append(":").append(toJson(val, level + 1, stackMap));
                    isFirst = false;
                } catch (Exception e) {
                    if (!jumpError) {
                        throw new IllegalStateException(e.getMessage(), e);
                    }
                }
            }
        }
        trimPrettyNewlineTail(buffer);
        appendPrettyNewline(buffer);
        appendPrettyPrefix(buffer, level);
        buffer.append("}");
        appendPrettyNewline(buffer);
        stackMap.remove(map);
        return buffer.toString();
    }

    protected String whenBean(Object obj, int level, IdentityHashMap<Object, Boolean> stackMap) {
        if (stackMap.containsKey(obj)) {
            if (!jumpError) {
                throw new IllegalStateException("to json circle dependency");
            }
        }
        stackMap.put(obj, Boolean.TRUE);
        StringBuffer buffer = new StringBuffer();
        buffer.append("{");
        appendPrettyNewline(buffer);
        if (Predicates.nonNull(obj)) {
            Class clazz = obj.getClass();
            Collection<Field> fields = ReflectResolver.getFields(clazz).keySet();
            List<Map.Entry<Field, String>> serializeFields = new ArrayList<>();
            for (Field item : fields) {
                if (Modifier.isStatic(item.getModifiers())) {
                    continue;
                }
                if (Modifier.isTransient(item.getModifiers())) {
                    if (!includeTransient) {
                        continue;
                    }
                }
                String name = item.getName();
                try {
                    if (fieldSerializeFilter != null) {
                        boolean ok = fieldSerializeFilter.test(item);
                        if (!ok) {
                            continue;
                        }
                    }
                    if (fieldNameExtractor != null) {
                        String extractName = fieldNameExtractor.apply(item);
                        if (extractName != null && !extractName.isEmpty()) {
                            name = extractName;
                        }
                    }
                    serializeFields.add(new AbstractMap.SimpleEntry<>(item, name));
                } catch (Exception e) {
                    if (!jumpError) {
                        throw new IllegalStateException(e.getMessage(), e);
                    }
                }
            }
            if (ordered) {
                List<Map.Entry<Field, String>> fieldList = new ArrayList<>(serializeFields);
                fieldList.sort(Comparator.comparing(Map.Entry::getValue));
                serializeFields = fieldList;
            }
            boolean isFirst = true;
            for (Map.Entry<Field, String> entry : serializeFields) {
                Field item = entry.getKey();
                String name = entry.getValue();
                try {
                    Object val = ReflectResolver.valueGet(obj, item);
                    if (nullExclude && Predicates.isNull(val)) {
                        continue;
                    }
                    if (!isFirst) {
                        trimPrettyNewlineTail(buffer);
                        buffer.append(sep);
                        appendPrettyNewline(buffer);
                    }
                    appendPrettyPrefix(buffer, level + 1);
                    buffer.append(quote).append(name).append(quote).append(":").append(toJson(val, level + 1, stackMap));
                    isFirst = false;
                } catch (Exception e) {
                    if (!jumpError) {
                        throw new IllegalStateException(e.getMessage(), e);
                    }
                }
            }
        }
        trimPrettyNewlineTail(buffer);
        appendPrettyNewline(buffer);
        appendPrettyPrefix(buffer, level);
        buffer.append("}");
        appendPrettyNewline(buffer);
        stackMap.remove(obj);
        return buffer.toString();
    }

    public void trimPrettyNewlineTail(StringBuffer buffer) {
        if (!pretty) {
            return;
        }
        int len = buffer.length();
        for (int i = len - 1; i > 0; i--) {
            char ch = buffer.charAt(i);
            if (ch == '\n') {
                buffer.setLength(i);
                return;
            }
            if (!Character.isWhitespace(ch)) {
                return;
            }
        }
    }

    protected StringBuffer appendPrettyNewline(StringBuffer buffer) {
        if (!pretty) {
            return buffer;
        }
        buffer.append("\n");
        return buffer;
    }

    protected StringBuffer appendPrettyPrefix(StringBuffer buffer, int level) {
        if (level <= 0) {
            return buffer;
        }
        if (!pretty) {
            return buffer;
        }
        for (int i = 0; i < level; i++) {
            buffer.append("\t");
        }
        return buffer;
    }

    @Override
    public JsonGenerator clone() {
        try {
            JsonGenerator clone = (JsonGenerator) super.clone();
            return clone;
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e.getMessage(), e);
        }
    }
}
