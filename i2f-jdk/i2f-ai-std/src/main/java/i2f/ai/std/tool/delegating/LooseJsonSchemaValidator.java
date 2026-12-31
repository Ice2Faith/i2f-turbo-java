package i2f.ai.std.tool.delegating;

import i2f.ai.std.tool.schema.JsonSchema;
import i2f.convert.obj.ObjectConvertor;
import i2f.reflect.vistor.Visitor;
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
                throw new ValidateException("object require string type, but not matched, at `" + path + "`");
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
                        throw new ValidateException("object require enum type, but not matched, at `" + path + "`");
                    }
                }
            }
            return;
        }
        if (JsonSchema.SchemaType.NUMBER.equals(type)) {
            if (obj != null && !TypeOf.instanceOf(obj, Number.class)) {
                throw new ValidateException("object require number type, but not matched, at `" + path + "`");
            }
            return;
        }
        if (JsonSchema.SchemaType.BOOLEAN.equals(type)) {
            if (obj != null && !TypeOf.instanceOf(obj, Boolean.class)) {
                throw new ValidateException("object require boolean type, but not matched, at `" + path + "`");
            }
            return;
        }
        if (JsonSchema.SchemaType.INTEGER.equals(type)) {
            if (obj != null && !TypeOf.instanceOf(obj, Number.class)) {
                throw new ValidateException("object require integer type, but not matched, at `" + path + "`");
            }
            return;
        }
        if (JsonSchema.SchemaType.OBJECT.equals(type)) {
            List<String> required = (List<String>) schema.get(JsonSchema.SchemaField.REQUIRED);
            if (obj == null) {
                if (required != null && !required.isEmpty()) {
                    throw new ValidateException("object require fields, but object is missing, at `" + path + "`");
                }
                return;
            }
            if (required != null && !required.isEmpty()) {
                for (String name : required) {
                    Object val = Visitor.visit(name, obj).get();
                    if (val == null) {
                        throw new ValidateException("object require field, but is missing, at `" + path + "." + name + "`");
                    }
                }
            }
            Map<String, Object> properties = (Map<String, Object>) schema.get(JsonSchema.SchemaField.PROPERTIES);
            if (properties != null) {
                for (Map.Entry<String, Object> entry : properties.entrySet()) {
                    String nextName = entry.getKey();
                    Map<String, Object> nextSchema = (Map<String, Object>) entry.getValue();
                    Object nextObj = Visitor.visit(nextName, obj).get();
                    validate(nextObj, path + "." + nextName, nextSchema);
                }
            }

            Object additional = schema.get(JsonSchema.SchemaField.ADDITIONAL_PROPERTIES);
            if (additional instanceof Map && obj != null) {
                Map<String, Object> additionalSchema = (Map<String, Object>) additional;
                Class<?> clazz = obj.getClass();
                if (obj instanceof Map) {
                    Map<?, ?> objMap = (Map<?, ?>) obj;
                    for (Map.Entry<?, ?> entry : objMap.entrySet()) {
                        validate(entry.getValue(), path + "." + entry.getKey(), additionalSchema);
                    }
                } else if (TypeOf.isBaseType(clazz)
                        || TypeOf.isBigDecimalCompatibleType(clazz)
                        || ObjectConvertor.isDateType(clazz)) {
                    throw new ValidateException("object require additional object, but found basic type, at `" + path + "`");
                } else if (TypeOf.typeOf(clazz, Iterable.class)
                        || clazz.isArray()) {
                    throw new ValidateException("object require additional object, but found array type, at `" + path + "`");
                } else {
                    // 其他 pojo 类，不进行验证
                }
            }
        }
        if (JsonSchema.SchemaType.ARRAY.equals(type)) {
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
                throw new ValidateException("object require array, but not matched, at `" + path + "`");
            }
        }
    }
}
