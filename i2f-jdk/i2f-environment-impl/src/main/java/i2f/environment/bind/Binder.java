package i2f.environment.bind;

import i2f.convert.obj.ObjectConvertor;
import i2f.environment.std.IEnvironment;
import i2f.reflect.ReflectResolver;
import i2f.reflect.RichConverter;
import i2f.text.StringUtils;
import i2f.typeof.TypeOf;
import i2f.typeof.token.TypeToken;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * @author Ice2Faith
 * @date 2026/12/23 10:13
 * @desc binder 提供将环境中的属性绑定到对象的能力
 * 特别说明：
 * 如果绑定到 Map 或是包含 Map 这种无确定性属性的情况
 * 依赖对应的 IEnvironment 提供的属性名遍历能力
 * 然而有些属性就是无法迭代的，因此也无法遍历，这种属性就无法被绑定到 Map
 * 一般情况下，建议使用明确的 Pojo 类来确定属性
 * 这样只依赖属性查找，不依赖属性遍历，能够最大化的进行对象绑定
 * 当然，IEnvironment 提供的属性名遍历，目标也是最大化提供遍历
 * 因此，大多数情况下，绑定到 Map 也是基本能够使用的
 */
public class Binder {
    @SuppressWarnings("unchecked")
    public static <T> T bindOf(String prefix, Class<T> clazz, IEnvironment env) throws Exception {
        return (T) new Binder().bind(prefix, clazz, env);
    }

    @SuppressWarnings("unchecked")
    public static <T> T bindOf(String prefix, TypeToken<T> token, IEnvironment env) throws Exception {
        return (T) new Binder().bind(prefix, token.type(), env);
    }

    public static Object bindOf(String prefix, Type type, IEnvironment env) throws Exception {
        return new Binder().bind(prefix, type, env);
    }

    public Object bind(String prefix, Type type, IEnvironment env) throws Exception {
        return bind(prefix, type, null, 20, env);
    }

    public Map<String, String> extractPrefixFlatMap(String prefix, IEnvironment env) {
        Map<String, String> flatMap = new LinkedHashMap<>();

        List<String> names = env.getPropertyNames();
        String normalPrefix = normalizeProperty(prefix) + ".";
        List<String> prefixArr = Arrays.stream(prefix.split("\\."))
                .map(String::trim)
                .filter(e -> !e.isEmpty())
                .collect(Collectors.toList());
        for (String name : names) {
            String normalName = normalizeProperty(name);
            if (!normalName.startsWith(normalPrefix)) {
                continue;
            }
            List<String> arr = Arrays.stream(name.split("\\."))
                    .map(String::trim)
                    .filter(e -> !e.isEmpty())
                    .collect(Collectors.toList());
            StringBuilder builder = new StringBuilder();
            for (int i = prefixArr.size(); i < arr.size(); i++) {
                if (i != prefixArr.size()) {
                    builder.append(".");
                }
                builder.append(arr.get(i));
            }
            String subName = builder.toString();
            String value = getProperty(name, env);
            flatMap.put(subName, value);
        }
        return flatMap;
    }

    public Object extractPrefixObject(String prefix, IEnvironment env) {
        Map<String, String> flatMap = extractPrefixFlatMap(prefix, env);
        return convertAsObjectTree(flatMap);
    }

    public String getProperty(String name, IEnvironment env) {
        // 是否有空字符串，当都找不到有效值时使用
        boolean hasEmptyValue = false;
        // 原始格式
        String ret = env.getProperty(name);
        hasEmptyValue = (hasEmptyValue || ret != null);
        if (ret != null && !ret.isEmpty()) {
            return ret;
        }
        // 规范化格式
        ret = env.getProperty(normalizeProperty(name));
        hasEmptyValue = (hasEmptyValue || ret != null);
        if (ret != null && !ret.isEmpty()) {
            return ret;
        }
        // 驼峰风格
        ret = env.getProperty(partMapperProperty(name, StringUtils::toCamel));
        hasEmptyValue = (hasEmptyValue || ret != null);
        if (ret != null && !ret.isEmpty()) {
            return ret;
        }
        // 下划线风格
        ret = env.getProperty(partMapperProperty(name, StringUtils::toUnderScore));
        hasEmptyValue = (hasEmptyValue || ret != null);
        if (ret != null && !ret.isEmpty()) {
            return ret;
        }
        // 环境变量风格 1
        ret = env.getProperty(partMapperProperty(name, StringUtils::toUnderScore)
                .replace(".", "_")
                .replace("[", "_")
                .replace("]", "_")
                .toUpperCase()

        );
        hasEmptyValue = (hasEmptyValue || ret != null);
        if (ret != null && !ret.isEmpty()) {
            return ret;
        }
        // 环境变量风格 2
        ret = env.getProperty(partMapperProperty(name, StringUtils::toPascal)
                .replace(".", "_")
                .replace("[", "_")
                .replace("]", "_")
                .toUpperCase()
        );
        hasEmptyValue = (hasEmptyValue || ret != null);
        if (ret != null && !ret.isEmpty()) {
            return ret;
        }

        // 开始暴力搜索
        String[] arr = name.split("\\.");
        List<Function<String, String>> styles = Arrays.asList(
                StringUtils::toSnake,
                StringUtils::toCamel,
                StringUtils::toUnderScore,
                StringUtils::toPascal,
                StringUtils::toLower,
                StringUtils::toUpper
        );

        // 初始化计数器：styleIndexes[i] 表示第 i 个位置当前选的是第几种形式
        int typeCnt = arr.length;
        int[] styleIndexes = new int[typeCnt];

        // 迭代：每轮构造一个组合，然后"进位"
        while (true) {
            // 根据当前计数构造组合
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < typeCnt; i++) {
                String part = styles.get(styleIndexes[i]).apply(arr[i]);
                if (i > 0) {
                    sb.append(".");
                }
                sb.append(part);
            }
            String findName = sb.toString();

            ret = env.getProperty(findName);
            hasEmptyValue = (hasEmptyValue || ret != null);
            if (ret != null && !ret.isEmpty()) {
                return ret;
            }

            // 从最末位开始进位
            int pos = typeCnt - 1;
            while (pos >= 0) {
                styleIndexes[pos]++;
                if (styleIndexes[pos] < styles.size()) {
                    break; // 该位未溢出，进位完成
                }
                styleIndexes[pos] = 0; // 该位溢出，归零，继续向高位进位
                pos--;
            }

            if (pos < 0) {
                break; // 最高位也溢出，说明遍历完毕
            }
        }

        return hasEmptyValue ? "" : null;
    }

    public Object convertAsObjectTree(Map<String, String> flatMap) {
        Map<String, Object> map = new LinkedHashMap<>();
        List<Object> list = new ArrayList<>();
        for (Map.Entry<String, String> entry : flatMap.entrySet()) {
            String key = entry.getKey();
            String[] arr = key.split("\\.");
            String name = arr[0];
            if (name.startsWith("[")) {
                int idx = name.lastIndexOf("[");
                String suffix = name.substring(idx + 1, name.length() - 1).trim();
                int listIndex = -1;
                try {
                    listIndex = Integer.parseInt(suffix);
                } catch (Exception e) {
                    // ignore
                }
                convertAsListTreeNext(arr, 1, entry.getValue(), list, listIndex);
            } else {
                convertAsMapTreeNext(arr, 0, entry.getValue(), map);
            }
        }
        if (!map.isEmpty()) {
            return map;
        }
        if (!list.isEmpty()) {
            return list;
        }
        return map;
    }

    public String normalizeProperty(String str) {
        return partMapperProperty(str, StringUtils::toSnake);
    }

    public String partMapperProperty(String str, Function<String, String> partMapper) {
        if (str == null || str.isEmpty()) {
            return str;
        }
        StringBuilder builder = new StringBuilder();
        String[] parts = str.split("\\.");
        for (String item : parts) {
            item = item.trim();
            if (item.isEmpty()) {
                continue;
            }
            String suffix = "";
            int idx = item.lastIndexOf("[");
            if (idx >= 0) {
                suffix = item.substring(idx).trim();
                item = item.substring(0, idx).trim();
            }
            item = partMapper.apply(item);
            if (builder.length() > 0) {
                builder.append(".");
            }
            builder.append(item).append(suffix);
        }
        return builder.toString();
    }

    protected Object bind(String prefix, Type type, Type[] relTypes, int level, IEnvironment env) throws Exception {
        if (level < 0) {
            return null;
        }
        Class<?> clazz = TypeToken.rawType(type);

        if (TypeOf.isBaseType(clazz)
                || TypeOf.isBigDecimalCompatibleType(clazz)
                || ObjectConvertor.isDateType(clazz)) {
            String val = getProperty(prefix, env);
            return ObjectConvertor.tryConvertAsType(val, clazz);
        }
        if (Object.class.equals(type)) {
            Map<String, String> flatMap = extractPrefixFlatMap(prefix, env);
            if (flatMap.isEmpty()) {
                // 无前缀属性，那就只可能是直接的值
                String val = getProperty(prefix, env);
                return val;
            }
            Object map = convertAsObjectTree(flatMap);
            return map;
        }
        if (TypeOf.typeOf(clazz, Map.class)) {
            Map<String, String> flatMap = extractPrefixFlatMap(prefix, env);
            Object map = convertAsObjectTree(flatMap);
            return RichConverter.convert2Type(map, type, relTypes, true);
        }
        if (TypeOf.typeOf(clazz, Iterable.class)
                || clazz.isArray()) {

            // 回退上一级 prefix
            int lidx = prefix.lastIndexOf(".");
            String lsuffix = prefix.substring(lidx + 1);
            prefix = prefix.substring(0, lidx);

            Map<String, String> flatMap = extractPrefixFlatMap(prefix, env);

            // 仅过滤需要处理的额部分，减少后续处理量
            Map<String, String> filteredFlatMap = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : flatMap.entrySet()) {
                String key = entry.getKey();
                if (key.startsWith(lsuffix)) {
                    filteredFlatMap.put(entry.getKey(), entry.getValue());
                }
            }

            Map<String, Object> rawMap = (Map<String, Object>) convertAsObjectTree(filteredFlatMap);
            Object map = rawMap.get(lsuffix);
            return RichConverter.convert2Type(map, type, relTypes, true);
        }

        Object ret = ReflectResolver.getInstance(clazz);
        if (level - 1 < 0) {
            return ret;
        }

        Map<Field, Class<?>> fields = ReflectResolver.getFields(clazz);

        Map<String, Type> typeMap = new LinkedHashMap<>();
        List<Type> typeList = new ArrayList<>();
        if (type instanceof ParameterizedType) {
            ParameterizedType parameterizedType = (ParameterizedType) type;
            TypeVariable<?>[] typeParams = clazz.getTypeParameters();
            Type[] actualArgs = parameterizedType.getActualTypeArguments();
            for (int i = 0; i < typeParams.length; i++) {
                typeMap.put(typeParams[i].getName(), actualArgs[i]);
                typeList.add(actualArgs[i]);
            }
        }

        for (Field field : fields.keySet()) {
            String name = field.getName();
            String nextPrefix = prefix + "." + name;
            try {
                Type genericType = field.getGenericType();
                if (genericType instanceof TypeVariable) {
                    TypeVariable<?> typeVariable = (TypeVariable<?>) genericType;
                    String typeName = typeVariable.getName();
                    Type realType = typeMap.get(typeName);
                    if (realType == null) {
                        realType = field.getType();
                    }
                    genericType = realType;
                }
                Object val = bind(nextPrefix, genericType, typeList.toArray(new Type[0]), level - 1, env);
                Object oldVal = ReflectResolver.valueGet(ret, field);
                if (val != null || oldVal == null) {
                    ReflectResolver.valueSet(ret, field, val);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        return ret;
    }

    protected void convertAsMapTreeNext(String[] parts, int index, String value, Map<String, Object> ret) {
        if (parts == null || index >= parts.length) {
            return;
        }
        String name = parts[index];
        if (!name.endsWith("]")) {
            if (index == parts.length - 1) {
                ret.put(name, value);
            } else {
                Map<String, Object> next = (Map<String, Object>) ret.computeIfAbsent(name, k -> new LinkedHashMap<>());
                convertAsMapTreeNext(parts, index + 1, value, next);
            }
        } else {
            int idx = name.lastIndexOf("[");
            String suffix = name.substring(idx + 1, name.length() - 1).trim();
            name = name.substring(0, idx);

            List<Object> list = (List<Object>) ret.computeIfAbsent(name, k -> new ArrayList<>());
            int nextIndex = -1;

            try {
                nextIndex = Integer.parseInt(suffix);
            } catch (Exception e) {
                // ignore
            }

            convertAsListTreeNext(parts, index + 1, value, list, nextIndex);

        }

    }

    protected void convertAsListTreeNext(String[] parts, int index, String value, List<Object> ret, int listIndex) {
        if (parts == null || index > parts.length) {
            return;
        }
        while (ret.size() < listIndex + 1) {
            ret.add(null);
        }

        if (index > parts.length - 1) {
            Object obj = ret.get(listIndex);
            if (obj == null) {
                ret.set(listIndex, value);
            }
            return;
        }

        String name = parts[index];
        if (!name.endsWith("]")) {
            Object obj = ret.get(listIndex);
            if (obj == null) {
                ret.set(listIndex, new LinkedHashMap<>());
            }
            Map<String, Object> map = (Map<String, Object>) ret.get(listIndex);
            if (index == parts.length - 1) {
                map.put(name, value);
            } else {
                Map<String, Object> next = (Map<String, Object>) map.computeIfAbsent(name, k -> new LinkedHashMap<>());
                convertAsMapTreeNext(parts, index + 1, value, next);
            }
        } else {
            Object obj = ret.get(listIndex);
            if (obj == null) {
                ret.set(listIndex, new LinkedHashMap<>());
            }
            Map<String, Object> map = (Map<String, Object>) ret.get(listIndex);

            int idx = name.lastIndexOf("[");
            String suffix = name.substring(idx + 1, name.length() - 1).trim();
            name = name.substring(0, idx);

            List<Object> list = (List<Object>) map.computeIfAbsent(name, k -> new ArrayList<>());
            int nextIndex = -1;

            try {
                nextIndex = Integer.parseInt(suffix);
            } catch (Exception e) {
                // ignore
            }

            convertAsListTreeNext(parts, index + 1, value, list, nextIndex);

        }
    }

}
