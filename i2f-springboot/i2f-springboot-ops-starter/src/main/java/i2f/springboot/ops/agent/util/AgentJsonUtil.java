package i2f.springboot.ops.agent.util;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.util.Map;

/**
 * Agent 模块 JSON 工具
 * <p>
 * 统一 Jackson 配置与异常包装，避免各适配器重复创建 ObjectMapper。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc JSON 转换工具
 */
public class AgentJsonUtil {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false);

    private AgentJsonUtil() {
    }

    /**
     * 获取共享的 ObjectMapper（忽略未知属性、允许空 Bean 序列化为空对象）
     *
     * @return 共享 ObjectMapper
     */
    public static ObjectMapper mapper() {
        return MAPPER;
    }

    /**
     * 对象序列化为紧凑 JSON 字符串
     *
     * @param obj 待序列化对象，为 null 时返回 null
     * @return JSON 字符串
     * @throws IllegalStateException 序列化失败时抛出
     */
    public static String toJson(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(obj);
        } catch (Exception e) {
            throw new IllegalStateException("json serialize error: " + e.getMessage(), e);
        }
    }

    /**
     * 对象序列化为格式化 JSON 字符串
     *
     * @param obj 待序列化对象，为 null 时返回 null
     * @return 格式化 JSON 字符串
     * @throws IllegalStateException 序列化失败时抛出
     */
    public static String toPrettyJson(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(obj);
        } catch (Exception e) {
            throw new IllegalStateException("json serialize error: " + e.getMessage(), e);
        }
    }

    /**
     * JSON 字符串反序列化为指定类型
     *
     * @param json  JSON 字符串，为 null 或空串时返回 null
     * @param clazz 目标类型
     * @param <T>   目标泛型
     * @return 反序列化对象
     * @throws IllegalStateException 反序列化失败时抛出
     */
    public static <T> T fromJson(String json, Class<T> clazz) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readValue(json, clazz);
        } catch (Exception e) {
            throw new IllegalStateException("json deserialize error: " + e.getMessage(), e);
        }
    }

    /**
     * JSON 字符串反序列化为泛型类型
     *
     * @param json          JSON 字符串，为 null 或空串时返回 null
     * @param typeReference 泛型类型引用
     * @param <T>           目标泛型
     * @return 反序列化对象
     * @throws IllegalStateException 反序列化失败时抛出
     */
    public static <T> T fromJson(String json, TypeReference<T> typeReference) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readValue(json, typeReference);
        } catch (Exception e) {
            throw new IllegalStateException("json deserialize error: " + e.getMessage(), e);
        }
    }

    /**
     * 解析 JSON 字符串为树模型
     *
     * @param json JSON 字符串，为 null 或空串时返回 null
     * @return JSON 树节点
     * @throws IllegalStateException 解析失败时抛出
     */
    public static JsonNode readTree(String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException("json parse error: " + e.getMessage(), e);
        }
    }

    /**
     * 对象转换为 Map
     *
     * @param obj 待转换对象，为 null 时返回 null
     * @return Map 结构
     * @throws IllegalArgumentException 无法转换时抛出
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> toMap(Object obj) {
        if (obj == null) {
            return null;
        }
        return MAPPER.convertValue(obj, Map.class);
    }

    /**
     * JSON 字符串解析为 Map
     *
     * @param json JSON 字符串，为 null 或空串时返回 null
     * @return Map 结构
     * @throws IllegalStateException 解析失败时抛出
     */
    public static Map<String, Object> readMap(String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            throw new IllegalStateException("json parse error: " + e.getMessage(), e);
        }
    }
}
