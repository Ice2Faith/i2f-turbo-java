package i2f.ai.std.agent.hitl.tools;

import i2f.ai.std.mcp.server.McpServerExpose;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolCallContextHolder;
import i2f.ai.std.tool.annotations.Tool;
import i2f.ai.std.tool.annotations.ToolParam;
import i2f.ai.std.tool.annotations.Tools;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.*;

/**
 * HitlAgent 引用回收内置工具
 * <p>
 * 将过长的历史工具结果或工具参数替换为 {@link #PROTOCOL}{@code xxx} 引用，原始内容存入会话回收映射
 * （经 {@link #setRecycleMap(Map)} 写入工具调用上下文）；
 * 模型通过 {@link #REF_CONTENT} 工具按引用读取原始内容。
 *
 * @author Ice2Faith
 * @date 2026/7/17 9:32
 * @desc 引用回收内置工具
 */
@McpServerExpose(false)
@Tools
public class RecycleTools {
    /**
     * 本类暴露的 {@link Tool} 方法名集合
     */
    private static final Set<String> exposeTools;

    static {
        Set<String> names = new HashSet<>();
        Method[] methods = RecycleTools.class.getDeclaredMethods();
        for (Method method : methods) {
            Tool ann = method.getAnnotation(Tool.class);
            if (ann == null) {
                continue;
            }
            String name = method.getName();
            String value = ann.value();
            if (value != null && !value.isEmpty()) {
                name = value;
            }
            names.add(name);
        }
        exposeTools = Collections.unmodifiableSet(names);
    }

    /**
     * 获取本类暴露的工具名集合副本
     */
    public static Set<String> toolNames() {
        return new HashSet<>(exposeTools);
    }

    /**
     * 引用协议前缀
     */
    public static final String PROTOCOL = "ref://";

    /**
     * 递归回收参数中的超长文本：超过 {@code recycleMinLength} 且占位文本更短时替换为引用并写入回收映射
     *
     * @param arguments        待回收参数（CharSequence / Map / List / 数组会被递归处理）
     * @param recycleMinLength 触发回收的最小内容长度
     * @param recycleMap       回收映射（可为 null，为 null 时仍返回占位文本但不记录原文）
     * @return 回收后的参数
     */
    public static Object recycleArguments(Object arguments, int recycleMinLength, Map<String, String> recycleMap) {
        if (arguments == null) {
            return arguments;
        }

        if (arguments instanceof CharSequence) {
            CharSequence str = (CharSequence) arguments;
            if (str.length() > recycleMinLength) {
                String refKey = PROTOCOL + UUID.randomUUID().toString().replace("-", "");

                String content = String.valueOf(arguments);
                String rep = "[recycled] content(" + content.length() + " chars) has recycled; use '" + refKey + "' by tool `" + REF_CONTENT + "` to got it if need!";
                if (rep.length() < content.length()) {
                    if (recycleMap != null) {
                        recycleMap.put(refKey, content);
                    }
                    return rep;
                }
            }
        } else if (arguments instanceof Map) {
            Map map = (Map) arguments;
            for (Object key : map.keySet()) {
                Object value = map.get(key);
                value = recycleArguments(value, recycleMinLength, recycleMap);
                map.put(key, value);
            }
        } else if (arguments instanceof List) {
            List col = (List) arguments;
            for (int i = 0; i < col.size(); i++) {
                Object obj = col.get(i);
                obj = recycleArguments(obj, recycleMinLength, recycleMap);
                col.set(i, obj);
            }
        } else if (arguments.getClass().isArray()) {
            int len = Array.getLength(arguments);
            for (int i = 0; i < len; i++) {
                Object obj = Array.get(arguments, i);
                obj = recycleArguments(obj, recycleMinLength, recycleMap);
                Array.set(arguments, i, obj);
            }
        }
        return arguments;
    }

    /**
     * 工具调用上下文中回收映射的键
     */
    public static final String CONTEXT_KEY_RECYCLE_MAP = RecycleTools.class.getName() + ".recycle_map";

    /**
     * 获取当前工具调用上下文的回收映射（未初始化时创建空映射）
     */
    public static Map<String, String> getRecycleMap() {
        return ToolCallContextHolder.getOr(CONTEXT_KEY_RECYCLE_MAP, HashMap::new);
    }

    /**
     * 设置当前工具调用上下文的回收映射
     */
    public static void setRecycleMap(Map<String, String> map) {
        ToolCallContextHolder.put(CONTEXT_KEY_RECYCLE_MAP, map);
    }

    /**
     * 工具名：按引用读取原始内容
     */
    public static final String REF_CONTENT = "ref_content";

    @Tool(
            value = REF_CONTENT,
            tags = {
                    AiTags.AUTO_VALUE
            },
            description = "get origin content which be recycled by '" + PROTOCOL + "xxx' url."
    )
    public Map<String, Object> ref_content(
            @ToolParam(value = "ref", description = "the ref url, for example '" + PROTOCOL + "xxx'.")
            String ref
    ) {
        // 从工具调用线程上下文获取会话回收映射
        Map<String, String> recycleMap = getRecycleMap();
        String content = recycleMap.get(ref);

        Map<String, Object> ret = new HashMap<>();
        if (content == null) {
            ret.put("content", null);
            ret.put("hints", "missing content found!");
            return ret;
        }
        ret.put("content", content);
        ret.put("hints", "content has found.");
        return ret;
    }
}
