package i2f.ai.std.tool.delegating;

import i2f.ai.std.tool.schema.JsonSchema;
import i2f.convert.obj.ObjectConvertor;
import i2f.reflect.ReflectResolver;
import i2f.typeof.TypeOf;

import java.lang.reflect.Array;
import java.util.List;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/12/31 14:01
 * @desc JsonSchema 验证器
 * 只对类型、约束进行验证
 * 不考虑，多字段的情况
 * 即，必填的参数有值，类型正确即可，枚举值在范围内等即可
 */
public class LooseJsonSchemaValidator {
    public static void validate(Object obj, Map<String, Object> schema) {
        validate(obj, "", schema);
    }

    public static void validate(Object obj, String path, Map<String, Object> schema) {
        if (schema == null || schema.isEmpty()) {
            return;
        }
        String type = (String) schema.get(JsonSchema.SchemaField.TYPE);

        if (JsonSchema.SchemaType.STRING.equals(type)) {
            if (obj != null && !TypeOf.instanceOf(obj, CharSequence.class)) {
                throw new ValidateException("require string type, but found " + typeName(obj) + " type, at `" + path + "`");
            }
            List<String> enumList = (List<String>) schema.get(JsonSchema.SchemaField.ENUM);
            if (enumList != null && !enumList.isEmpty()) {
                if (obj != null) {
                    String test = String.valueOf(obj);
                    boolean isMatched = false;
                    for (String item : enumList) {
                        if (test.equalsIgnoreCase(item)) {
                            isMatched = true;
                            break;
                        }
                    }
                    if (!isMatched) {
                        throw new ValidateException("require enum value in " + enumList + ", but found `" + test + "`, at `" + path + "`");
                    }
                }
            }
            return;
        }
        if (JsonSchema.SchemaType.NUMBER.equals(type)) {
            if (obj != null && !TypeOf.instanceOf(obj, Number.class)) {
                throw new ValidateException("require number type, but found " + typeName(obj) + " type, at `" + path + "`");
            }
            return;
        }
        if (JsonSchema.SchemaType.BOOLEAN.equals(type)) {
            if (obj != null && !TypeOf.instanceOf(obj, Boolean.class)) {
                throw new ValidateException("require boolean type, but found " + typeName(obj) + " type, at `" + path + "`");
            }
            return;
        }
        if (JsonSchema.SchemaType.INTEGER.equals(type)) {
            if (obj != null && !TypeOf.instanceOf(obj, Number.class)) {
                throw new ValidateException("require integer type, but found " + typeName(obj) + " type, at `" + path + "`");
            }
            return;
        }
        if (JsonSchema.SchemaType.OBJECT.equals(type)) {
            validateObject(obj, path, schema);
            return;
        }
        if (JsonSchema.SchemaType.ARRAY.equals(type)) {
            validateArray(obj, path, schema);
        }
    }

    /**
     * OBJECT 分支校验：
     * 入口先判定对象容器类型（仅 Map 或 POJO），避免 required/properties
     * 校验对非对象类型静默通过或抛非预期异常
     */
    private static void validateObject(Object obj, String path, Map<String, Object> schema) {
        // 入口类型校验：基础类型、日期、数组、Iterable 等非对象容器一律拒绝
        if (obj != null && !isObjectContainer(obj)) {
            throw new ValidateException("require object type, but found " + typeName(obj) + " type, at `" + path + "`");
        }
        List<String> required = (List<String>) schema.get(JsonSchema.SchemaField.REQUIRED);
        if (obj == null) {
            if (required != null && !required.isEmpty()) {
                throw new ValidateException("require fields " + required + ", but object is missing, at `" + path + "`");
            }
            return;
        }
        if (required != null && !required.isEmpty()) {
            for (String name : required) {
                if (!hasValue(obj, name)) {
                    throw new ValidateException("require field `" + name + "`, but is missing, at `" + childPath(path, name) + "`");
                }
            }
        }
        Map<String, Object> properties = (Map<String, Object>) schema.get(JsonSchema.SchemaField.PROPERTIES);
        if (properties != null) {
            for (Map.Entry<String, Object> entry : properties.entrySet()) {
                String nextName = entry.getKey();
                Map<String, Object> nextSchema = (Map<String, Object>) entry.getValue();
                Object nextObj = readValue(obj, nextName, path);
                validate(nextObj, childPath(path, nextName), nextSchema);
            }
        }

        Object additional = schema.get(JsonSchema.SchemaField.ADDITIONAL_PROPERTIES);
        if (additional instanceof Map) {
            Map<String, Object> additionalSchema = (Map<String, Object>) additional;
            if (obj instanceof Map) {
                Map<?, ?> objMap = (Map<?, ?>) obj;
                for (Map.Entry<?, ?> entry : objMap.entrySet()) {
                    validate(entry.getValue(), childPath(path, String.valueOf(entry.getKey())), additionalSchema);
                }
            }
            // 其他对象容器（POJO）不进行验证，与原有语义一致
        }
    }

    /**
     * ARRAY 分支校验
     */
    private static void validateArray(Object obj, String path, Map<String, Object> schema) {
        if (obj == null) {
            return;
        }
        Map<String, Object> itemSchema = (Map<String, Object>) schema.get(JsonSchema.SchemaField.ITEMS);
        if (TypeOf.instanceOf(obj, Iterable.class)) {
            Iterable iterable = (Iterable) obj;
            int index = 0;
            for (Object nextObj : iterable) {
                validate(nextObj, path + "[" + index + "]", itemSchema);
                index++;
            }
        } else if (obj.getClass().isArray()) {
            int len = Array.getLength(obj);
            for (int index = 0; index < len; index++) {
                Object nextObj = Array.get(obj, index);
                validate(nextObj, path + "[" + index + "]", itemSchema);
            }
        } else {
            throw new ValidateException("require array type, but found " + typeName(obj) + " type, at `" + path + "`");
        }
    }

    /**
     * 对象容器判定：仅 Map 与 POJO（非基础类型、非日期、非数组、非 Iterable）
     * 可承载 required/properties 字段校验，其余类型一律拒绝
     */
    private static boolean isObjectContainer(Object obj) {
        Class<?> clazz = obj.getClass();
        if (TypeOf.typeOf(clazz, Map.class)) {
            return true;
        }
        if (TypeOf.isBaseType(clazz)
                || TypeOf.isBigDecimalCompatibleType(clazz)
                || ObjectConvertor.isDateType(clazz)
                || TypeOf.typeOf(clazz, Iterable.class)
                || clazz.isArray()) {
            return false;
        }
        return true;
    }

    /**
     * required 字段存在性判定：
     * Map 用 containsKey 判定（键存在且值非空才算有值）；
     * POJO 用字段存在性判定（字段存在且值非空才算有值）；
     * 避免 Visitor 对 Map 键与 POJO 字段访问行为差异导致的漏检
     */
    private static boolean hasValue(Object obj, String name) {
        if (obj instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) obj;
            return map.containsKey(name) && map.get(name) != null;
        }
        if (ReflectResolver.getField(obj.getClass(), name) == null) {
            return false;
        }
        try {
            return ReflectResolver.valueGet(obj, name) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 字段值读取：
     * Map 用 get 直接取值（避免 Visitor 路径解析差异）；
     * POJO 用 ReflectResolver.valueGet，读取失败抛 ValidateException（携带路径）
     */
    private static Object readValue(Object obj, String name, String path) {
        if (obj instanceof Map) {
            return ((Map<?, ?>) obj).get(name);
        }
        try {
            return ReflectResolver.valueGet(obj, name);
        } catch (Exception e) {
            throw new ValidateException("require field `" + name + "`, but read error: " + e.getMessage() + ", at `" + childPath(path, name) + "`", e);
        }
    }

    /**
     * 子路径拼接：顶层路径为空时直接返回字段名，避免产生前导点
     */
    private static String childPath(String path, String name) {
        if (path == null || path.isEmpty()) {
            return name;
        }
        return path + "." + name;
    }

    /**
     * 实际类型描述（错误信息用）
     */
    private static String typeName(Object obj) {
        if (obj == null) {
            return "null";
        }
        return obj.getClass().getSimpleName();
    }
}
