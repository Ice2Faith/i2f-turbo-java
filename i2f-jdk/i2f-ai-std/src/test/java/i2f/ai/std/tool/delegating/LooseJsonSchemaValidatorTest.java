package i2f.ai.std.tool.delegating;

import i2f.ai.std.tool.schema.JsonSchema;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * LooseJsonSchemaValidator 单元测试（plain main 风格，无网络依赖）
 * <p>
 * 覆盖修复点：
 * OBJECT 入口类型校验（String/Number/Boolean/日期/数组/Iterable 一律拒绝）；
 * required 判定（Map 用 containsKey、POJO 用字段存在性，值 null 视为缺失）；
 * 错误信息携带期望类型、实际类型与完整路径（如 `a.b[0].c`）；
 * 并回归原有宽松语义（schema 空、枚举大小写不敏感、Number 宽松、数组、null 容错等）。
 *
 * @author Ice2Faith
 * @date 2026/12/31
 * @desc 委托调用 schema 验证器单元测试
 */
public class LooseJsonSchemaValidatorTest {

    private static int passed = 0;

    public static void main(String[] args) throws Throwable {
        testNullOrEmptySchema();
        testStringType();
        testStringEnum();
        testNumberType();
        testIntegerType();
        testBooleanType();
        testArrayType();
        testArrayTypeMismatch();
        testObjectMapValid();
        testObjectMapRequiredMissing();
        testObjectMapRequiredNullValue();
        testObjectPojoValid();
        testObjectPojoRequiredMissingField();
        testObjectPojoRequiredNullValue();
        testObjectRejectBaseType();
        testObjectRejectDateType();
        testObjectRejectArrayType();
        testObjectRejectIterableType();
        testObjectNullWithoutRequired();
        testObjectNullWithRequired();
        testNestedPathErrorInfo();
        testNestedArrayPathErrorInfo();
        testAdditionalPropertiesMap();
        testAdditionalPropertiesIgnorePojo();
        testPojoReadError();
        System.out.println("all passed: " + passed);
    }

    /**
     * 测试 POJO 载体（无 getter，走字段访问路径）
     */
    public static class DemoPojo {
        public String name;
        public Integer age;
        public DemoPojo child;
        public String[] tags;

        public DemoPojo() {
        }

        public DemoPojo(String name, Integer age) {
            this.name = name;
            this.age = age;
        }
    }

    private static Map<String, Object> schema(String type) {
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put(JsonSchema.SchemaField.TYPE, type);
        return ret;
    }

    private static Map<String, Object> objSchema(Map<String, Object> properties, String... required) {
        Map<String, Object> ret = schema(JsonSchema.SchemaType.OBJECT);
        if (properties != null) {
            ret.put(JsonSchema.SchemaField.PROPERTIES, properties);
        }
        if (required != null && required.length > 0) {
            ret.put(JsonSchema.SchemaField.REQUIRED, Arrays.asList(required));
        }
        return ret;
    }

    private static void pass() {
        passed++;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("ASSERT FAIL: " + message);
        }
    }

    private static void expectValid(Object obj, Map<String, Object> schema) {
        LooseJsonSchemaValidator.validate(obj, schema);
    }

    private static ValidateException expectInvalid(Object obj, Map<String, Object> schema, String messageContains) {
        try {
            LooseJsonSchemaValidator.validate(obj, schema);
        } catch (ValidateException e) {
            String message = e.getMessage();
            if (messageContains != null && !message.contains(messageContains)) {
                throw new AssertionError("ASSERT FAIL: exception message not contains [" + messageContains + "], actual: " + message);
            }
            return e;
        }
        throw new AssertionError("ASSERT FAIL: expect ValidateException containing [" + messageContains + "]");
    }

    private static void testNullOrEmptySchema() {
        expectValid("anything", null);
        expectValid(123, new LinkedHashMap<String, Object>());
        pass();
    }

    private static void testStringType() {
        Map<String, Object> schema = schema(JsonSchema.SchemaType.STRING);
        expectValid("hello", schema);
        expectValid(null, schema);
        expectInvalid(123, schema, "require string type, but found Integer type, at `");
        pass();
    }

    private static void testStringEnum() {
        Map<String, Object> schema = schema(JsonSchema.SchemaType.STRING);
        schema.put(JsonSchema.SchemaField.ENUM, Arrays.asList("red", "blue"));
        expectValid("red", schema);
        expectValid("RED", schema);
        expectValid(null, schema);
        expectInvalid("yellow", schema, "require enum value in [red, blue], but found `yellow`, at `");
        pass();
    }

    private static void testNumberType() {
        Map<String, Object> schema = schema(JsonSchema.SchemaType.NUMBER);
        expectValid(1.5, schema);
        expectValid(new BigDecimal("3.14"), schema);
        expectValid(null, schema);
        expectInvalid("1.5", schema, "require number type, but found String type, at `");
        pass();
    }

    private static void testIntegerType() {
        Map<String, Object> schema = schema(JsonSchema.SchemaType.INTEGER);
        expectValid(123, schema);
        // 宽松语义：小数也通过 Number 判定（与 RichConverter 转换兼容）
        expectValid(3.14, schema);
        expectInvalid("123", schema, "require integer type, but found String type, at `");
        pass();
    }

    private static void testBooleanType() {
        Map<String, Object> schema = schema(JsonSchema.SchemaType.BOOLEAN);
        expectValid(true, schema);
        expectValid(null, schema);
        expectInvalid("true", schema, "require boolean type, but found String type, at `");
        pass();
    }

    private static void testArrayType() {
        Map<String, Object> schema = schema(JsonSchema.SchemaType.ARRAY);
        schema.put(JsonSchema.SchemaField.ITEMS, schema(JsonSchema.SchemaType.STRING));
        expectValid(Arrays.asList("a", "b"), schema);
        expectValid(new String[]{"a", "b"}, schema);
        expectValid(null, schema);
        pass();
    }

    private static void testArrayTypeMismatch() {
        Map<String, Object> schema = schema(JsonSchema.SchemaType.ARRAY);
        expectInvalid("abc", schema, "require array type, but found String type, at `");
        pass();
    }

    private static void testObjectMapValid() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("name", schema(JsonSchema.SchemaType.STRING));
        properties.put("age", schema(JsonSchema.SchemaType.INTEGER));
        Map<String, Object> schema = objSchema(properties, "name", "age");
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("name", "Tom");
        obj.put("age", 18);
        expectValid(obj, schema);
        pass();
    }

    private static void testObjectMapRequiredMissing() {
        Map<String, Object> schema = objSchema(null, "name", "age");
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("name", "Tom");
        expectInvalid(obj, schema, "require field `age`, but is missing, at `age`");
        pass();
    }

    private static void testObjectMapRequiredNullValue() {
        Map<String, Object> schema = objSchema(null, "name");
        Map<String, Object> obj = new LinkedHashMap<>();
        // 键存在但值为 null，仍视为缺失
        obj.put("name", null);
        expectInvalid(obj, schema, "require field `name`, but is missing, at `name`");
        pass();
    }

    private static void testObjectPojoValid() {
        Map<String, Object> schema = objSchema(null, "name", "age");
        expectValid(new DemoPojo("Tom", 18), schema);
        pass();
    }

    private static void testObjectPojoRequiredMissingField() {
        Map<String, Object> schema = objSchema(null, "noSuchField");
        expectInvalid(new DemoPojo("Tom", 18), schema, "require field `noSuchField`, but is missing, at `noSuchField`");
        pass();
    }

    private static void testObjectPojoRequiredNullValue() {
        Map<String, Object> schema = objSchema(null, "name");
        // 字段存在但值为 null，仍视为缺失
        expectInvalid(new DemoPojo(null, 18), schema, "require field `name`, but is missing, at `name`");
        pass();
    }

    private static void testObjectRejectBaseType() {
        Map<String, Object> schema = objSchema(null, "name");
        expectInvalid("hello", schema, "require object type, but found String type, at `");
        expectInvalid(123, schema, "require object type, but found Integer type, at `");
        expectInvalid(true, schema, "require object type, but found Boolean type, at `");
        pass();
    }

    private static void testObjectRejectDateType() {
        Map<String, Object> schema = objSchema(null, "name");
        expectInvalid(new Date(), schema, "require object type, but found Date type, at `");
        expectInvalid(LocalDateTime.now(), schema, "require object type, but found LocalDateTime type, at `");
        pass();
    }

    private static void testObjectRejectArrayType() {
        Map<String, Object> schema = objSchema(null, "name");
        expectInvalid(new String[]{"a"}, schema, "require object type, but found String[] type, at `");
        pass();
    }

    private static void testObjectRejectIterableType() {
        Map<String, Object> schema = objSchema(null, "name");
        expectInvalid(new ArrayList<>(Arrays.asList("a")), schema, "require object type, but found ArrayList type, at `");
        pass();
    }

    private static void testObjectNullWithoutRequired() {
        Map<String, Object> schema = objSchema(null);
        expectValid(null, schema);
        pass();
    }

    private static void testObjectNullWithRequired() {
        Map<String, Object> schema = objSchema(null, "name");
        expectInvalid(null, schema, "require fields [name], but object is missing, at `");
        pass();
    }

    private static void testNestedPathErrorInfo() {
        // a.b 应为 integer，实际为 String → 路径 a.b
        Map<String, Object> bSchema = schema(JsonSchema.SchemaType.INTEGER);
        Map<String, Object> aProperties = new LinkedHashMap<>();
        aProperties.put("b", bSchema);
        Map<String, Object> rootProperties = new LinkedHashMap<>();
        rootProperties.put("a", objSchema(aProperties));
        Map<String, Object> schema = objSchema(rootProperties);

        Map<String, Object> b = new LinkedHashMap<>();
        b.put("b", "not-int");
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("a", b);
        expectInvalid(a, schema, "require integer type, but found String type, at `a.b`");
        pass();
    }

    private static void testNestedArrayPathErrorInfo() {
        // list[1].c 应为 boolean，实际为 String → 路径 list[1].c
        Map<String, Object> cSchema = schema(JsonSchema.SchemaType.BOOLEAN);
        Map<String, Object> itemProperties = new LinkedHashMap<>();
        itemProperties.put("c", cSchema);
        Map<String, Object> itemSchema = objSchema(itemProperties);
        Map<String, Object> listSchema = schema(JsonSchema.SchemaType.ARRAY);
        listSchema.put(JsonSchema.SchemaField.ITEMS, itemSchema);
        Map<String, Object> rootProperties = new LinkedHashMap<>();
        rootProperties.put("list", listSchema);
        Map<String, Object> schema = objSchema(rootProperties);

        Map<String, Object> obj = new LinkedHashMap<>();
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(new LinkedHashMap<String, Object>());
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("c", "yes");
        list.add(second);
        obj.put("list", list);
        expectInvalid(obj, schema, "require boolean type, but found String type, at `list[1].c`");
        pass();
    }

    private static void testAdditionalPropertiesMap() {
        Map<String, Object> schema = objSchema(null);
        schema.put(JsonSchema.SchemaField.ADDITIONAL_PROPERTIES, schema(JsonSchema.SchemaType.INTEGER));
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("k1", 1);
        obj.put("k2", 2);
        expectValid(obj, schema);

        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("k1", "not-int");
        expectInvalid(bad, schema, "require integer type, but found String type, at `k1`");
        pass();
    }

    private static void testAdditionalPropertiesIgnorePojo() {
        Map<String, Object> schema = objSchema(null);
        schema.put(JsonSchema.SchemaField.ADDITIONAL_PROPERTIES, schema(JsonSchema.SchemaType.INTEGER));
        // POJO 不做 additionalProperties 验证（与原有语义一致）
        expectValid(new DemoPojo("Tom", 18), schema);
        pass();
    }

    private static void testPojoReadError() {
        // properties 含 POJO 不存在的字段（非 required）→ 读取失败抛 ValidateException 带路径
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("noSuchField", schema(JsonSchema.SchemaType.STRING));
        Map<String, Object> schema = objSchema(properties);
        expectInvalid(new DemoPojo("Tom", 18), schema, "read error");
        pass();
    }
}
