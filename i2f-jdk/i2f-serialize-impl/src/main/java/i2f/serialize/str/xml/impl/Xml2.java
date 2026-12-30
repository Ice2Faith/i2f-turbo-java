package i2f.serialize.str.xml.impl;

import i2f.reflect.ReflectResolver;
import i2f.xml.XmlUtil;
import i2f.xml.data.Xml;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Data
@NoArgsConstructor
public class Xml2 {
    public static final Xml2 INSTANCE = new Xml2();

    public static interface Type {
        String NULL = "null";
        String OBJECT = "object";
        String ARRAY = "array";
        String DATETIME = "datetime";
        String DATE = "date";
        String TIME = "time";
        String STRING = "string";
        String NUMBER = "number";
        String BOOLEAN = "boolean";
        String ENUM = "enum";
        String BINARY = "binary";
    }

    public static interface Const {
        String TYPE = "type";
        String ITEM = "item";
        String ROOT = "root";
        String TEXT = "text";
        String NULL = "null";
    }


    public static ThreadLocal<SimpleDateFormat> dateFmt = ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd HH:mm:ss SSS"));
    public static DateTimeFormatter dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss SSS");
    public static DateTimeFormatter dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    public static DateTimeFormatter timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss");

    public boolean excludeNull = true;
    public boolean withType = true;

    public Xml2(boolean excludeNull, boolean withType) {
        this.excludeNull = excludeNull;
        this.withType = withType;
    }

    protected String toXmlArray(Object arr) {
        if (arr == null) {
            return "";
        }
        if (!arr.getClass().isArray()) {
            return toXml(arr);
        }
        StringBuilder builder = new StringBuilder();
        int arrLen = Array.getLength(arr);
        for (int i = 0; i < arrLen; i += 1) {
            Object val = Array.get(arr, i);
            val2Xml(builder, Const.ITEM, val);
        }
        return builder.toString();
    }

    protected String toXmlCollection(Collection col) {
        StringBuilder builder = new StringBuilder();
        for (Object item : col) {
            val2Xml(builder, Const.ITEM, item);
        }
        return builder.toString();
    }

    protected String toXmlMap(Map map) {
        StringBuilder builder = new StringBuilder();
        for (Object item : map.keySet()) {
            String tagName = String.valueOf(item);
            Object val = map.get(item);
            val2Xml(builder, tagName, val);
        }
        return builder.toString();
    }

    protected String toXmlBean(Object obj) {
        if (obj == null) {
            return toXmlNull();
        }
        Class<?> clazz = obj.getClass();
        StringBuilder builder = new StringBuilder();
        Set<Field> fields = ReflectResolver.getFields(clazz).keySet();
        for (Field item : fields) {
            if (Modifier.isStatic(item.getModifiers())
                    || Modifier.isTransient(item.getModifiers())) {
                continue;
            }
            String tagName = item.getName();
            try {
                Object val = ReflectResolver.valueGet(obj, item);
                val2Xml(builder, tagName, val);
            } catch (Exception e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        }
        return builder.toString();
    }

    protected String toXmlDate(Date date) {
        return dateFmt.get().format(date);
    }

    protected String toXmlDate(LocalDateTime date) {
        return dateTimeFormatter.format(date);
    }

    protected String toXmlDate(LocalDate date) {
        return dateFormatter.format(date);
    }

    protected String toXmlDate(LocalTime date) {
        return timeFormatter.format(date);
    }

    protected String toXmlBinary(byte[] arr) {
        return Base64.getEncoder().encodeToString(arr);
    }

    public String toXmlString(String str) {
        if (str == null) {
            return "";
        }
        return XmlUtil.escapeXmlComponent(str);
    }

    protected String toXmlNumber(Number num) {
        return String.valueOf(num);
    }

    protected String toXmlBoolean(Boolean val) {
        return String.valueOf(val);
    }

    protected String toXmlEnum(Enum val) {
        return val.name();
    }

    protected String toXmlNull() {
        if (excludeNull) {
            return "";
        } else {
            return Const.NULL;
        }
    }

    protected void appendXmlTag(StringBuilder builder, String type, String tag, String inner) {
        appendXmlTagPrefix(builder, type, tag);
        builder.append(inner);
        appendXmlTagSuffix(builder, tag);
    }

    protected void appendXmlTagSuffix(StringBuilder builder, String tag) {
        builder.append("</");
        builder.append(tag);
        builder.append(">");
    }

    protected void appendXmlTagPrefix(StringBuilder builder, String type, String tag) {
        builder.append('<');
        builder.append(tag);
        if (type != null && withType) {
            builder.append(" ").append(Const.TYPE).append("=\"");
            builder.append(type);
            builder.append("\"");
        }
        builder.append('>');
    }

    public String toXml(Object obj) {
        return toXml(obj, null, false);
    }

    public String toXml(Object obj, String rootTagName) {
        return toXml(obj, rootTagName, false);
    }

    public String toXml(Object obj, String rootTagName, boolean withDeclare) {
        if (obj == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        if (withDeclare) {
            builder.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        }
        if (rootTagName == null || rootTagName.isEmpty()) {
            rootTagName = Const.ROOT;
        }
        val2Xml(builder, rootTagName, obj);
        return builder.toString();
    }

    protected void val2Xml(StringBuilder builder, String tagName, Object val) {
        if (val == null) {
            if (excludeNull) {
                return;
            }
            appendXmlTag(builder, Type.NULL, tagName, toXmlNull());
        } else if (val instanceof Map) {
            appendXmlTag(builder, Type.OBJECT, tagName, toXmlMap((Map) val));
        } else if (val instanceof Collection) {
            appendXmlTag(builder, Type.ARRAY, tagName, toXmlCollection((Collection) val));
        } else if (val.getClass().isArray()) {
            appendXmlTag(builder, Type.ARRAY, tagName, toXmlArray(val));
        } else if (val instanceof Date) {
            appendXmlTag(builder, Type.DATETIME, tagName, toXmlDate((Date) val));
        } else if (val instanceof LocalDateTime) {
            appendXmlTag(builder, Type.DATETIME, tagName, toXmlDate((LocalDateTime) val));
        } else if (val instanceof LocalDate) {
            appendXmlTag(builder, Type.DATE, tagName, toXmlDate((LocalDate) val));
        } else if (val instanceof LocalTime) {
            appendXmlTag(builder, Type.TIME, tagName, toXmlDate((LocalTime) val));
        } else if (val instanceof String) {
            appendXmlTag(builder, Type.STRING, tagName, toXmlString((String) val));
        } else if (val instanceof Number) {
            appendXmlTag(builder, Type.NUMBER, tagName, toXmlNumber((Number) val));
        } else if (val instanceof Boolean) {
            appendXmlTag(builder, Type.BOOLEAN, tagName, toXmlBoolean((Boolean) val));
        } else if (val.getClass().isEnum()) {
            appendXmlTag(builder, Type.ENUM, tagName, toXmlEnum((Enum) val));
        } else if (val instanceof byte[]) {
            appendXmlTag(builder, Type.BINARY, tagName, toXmlBinary((byte[]) val));
        } else {
            appendXmlTag(builder, Type.OBJECT, tagName, toXmlBean(val));
        }
    }

    // /////////////////////////////////////////////////
    public Object parseXml(String xml) throws Exception {
        Xml dom = XmlUtil.parseXmlSax(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        Xml rootNode = XmlUtil.getRootNode(dom);
        return parseXml(rootNode);
    }

    public Object parseXml(Xml root) throws Exception {
        try {
            if (root == null) {
                return null;
            }
            if (Xml.Type.COMMENT == root.getType()) {
                return null;
            }
            String type = getNodeType(root);
            if (type == null || type.isEmpty()) {
                type = detectNodeType(root);
            }
            if (Type.OBJECT.equals(type)) {
                Map<String, Object> ret = new LinkedHashMap<>();
                List<Xml> children = root.getChildren();
                if (children != null) {
                    for (Xml item : children) {
                        if (Xml.Type.COMMENT == item.getType()) {
                            continue;
                        }
                        String name = item.getName();
                        Object value = parseXml(item);
                        ret.put(name, value);
                    }
                }
                return ret;
            } else if (Type.ARRAY.equals(type)) {
                List<Object> ret = new ArrayList<>();
                List<Xml> children = root.getChildren();
                if (children != null) {
                    for (Xml item : children) {
                        if (Xml.Type.COMMENT == item.getType()) {
                            continue;
                        }
                        Object val = parseXml(item);
                        ret.add(val);
                    }
                }
                return ret;
            } else if (Type.STRING.equals(type)) {
                return parseXmlString(root.getValue());
            } else if (Type.NUMBER.equals(type)) {
                return new BigDecimal(parseXmlString(root.getValue()).trim());
            } else if (Type.BOOLEAN.equals(type)) {
                return strictParseBoolean(parseXmlString(root.getValue()).trim().toLowerCase());
            } else if (Type.DATETIME.equals(type)) {
                return Xml2.dateFmt.get().parse(parseXmlString(root.getValue()).trim());
            } else if (Type.DATE.equals(type)) {
                return LocalDate.parse(parseXmlString(root.getValue()).trim(), Xml2.dateFormatter);
            } else if (Type.TIME.equals(type)) {
                return LocalTime.parse(parseXmlString(root.getValue()).trim(), Xml2.timeFormatter);
            } else if (Type.ENUM.equals(type)) {
                return parseXmlString(root.getValue()).trim();
            } else if (Type.NULL.equals(type)) {
                return null;
            } else if (Type.BINARY.equals(type)) {
                return Base64.getDecoder().decode(parseXmlString(root.getValue()).trim());
            } else if (Const.TEXT.equals(type)) {
                // 无明确类型，但是是明确的文本叶子节点，需要自动推测类型
                return tryAutoType(parseXmlString(root.getValue()));
            }
            throw new IllegalArgumentException("un-support data type [" + type + "]");
        } catch (Exception e) {
            throw new IllegalArgumentException(e.getMessage() + ", at node: " + root.getType() + " " + root.getName() + " " + root.getLocationLineNumber() + ":" + root.getLocationColumnNumber(), e);
        }
    }

    public String parseXmlString(String str) {
        return XmlUtil.unescapeXml(str);
    }

    public boolean strictParseBoolean(String str) {
        if (str != null) {
            if ("true".equals(str)) {
                return true;
            }
            if ("false".equals(str)) {
                return false;
            }
        }
        throw new IllegalArgumentException("parse boolean mis-matched.");
    }

    public String getNodeType(Xml root) {
        if (root == null) {
            return null;
        }
        return root.getAttributeValue(Const.TYPE);
    }

    public String detectNodeType(Xml root) {
        if (root == null) {
            return null;
        }
        List<Xml> children = root.getChildren();
        if (children == null) {
            return null;
        }
        boolean onlyText = true;
        for (Xml node : children) {
            Xml.Type type = node.getType();
            if (Xml.Type.ELEMENT == type) {
                String name = node.getName();
                if (Const.ITEM.equals(name)) {
                    return Type.ARRAY;
                }
                return Type.OBJECT;
            }
            if (Xml.Type.TEXT != type
                    && Xml.Type.CDATA != type
                    && Xml.Type.COMMENT != type) {
                onlyText = false;
            }
        }
        return onlyText ? Const.TEXT : null;
    }

    public Object tryAutoType(String text) {
        if (text == null) {
            return null;
        }
        String str = text.trim();
        if (Const.NULL.equals(str.toLowerCase())) {
            return null;
        }
        try {
            return new BigDecimal(str);
        } catch (Exception e) {
            // ignore
        }
        try {
            String ls = str.toLowerCase();
            return strictParseBoolean(ls);
        } catch (Exception e) {
            // ignore
        }
        try {
            return dateFmt.get().parse(str);
        } catch (Exception e) {
            // ignore
        }
        try {
            return LocalDateTime.parse(str, dateTimeFormatter);
        } catch (Exception e) {
            // ignore
        }
        try {
            return LocalDate.parse(str, dateFormatter);
        } catch (Exception e) {
            // ignore
        }
        try {
            return LocalTime.parse(str, timeFormatter);
        } catch (Exception e) {
            // ignore
        }
        return text;
    }


}
