package com.knowledgebase.backend;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 为现有动态业务对象提供 JSON、映射和列表辅助方法。
 */
public final class Jsons {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 工具类无需实例化。
     */
    private Jsons() { }

    /**
     * 读取 JSON 对象；空值返回空映射，类型错误返回业务异常。
     */
    public static Map<String, Object> object(Object value) {
        if (value == null) return new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) return (Map<String, Object>) map;
        throw new ApiException(400, "请求内容无效");
    }

    /**
     * 读取 JSON 数组；空值返回空列表，类型错误返回业务异常。
     */
    public static List<Object> array(Object value) {
        if (value == null) return new ArrayList<>();
        if (value instanceof List<?> list) return (List<Object>) list;
        throw new ApiException(400, "请求内容无效");
    }

    /**
     * 将任意非空值转换为字符串。
     */
    public static String str(Object value) { return value == null ? "" : String.valueOf(value); }
    /**
     * 从映射的指定字段读取字符串。
     */
    public static String str(Map<String, Object> map, String key) { return str(map.get(key)); }
    /**
     * 将数值或数字字符串转换为整数。
     */
    public static int number(Object value) { return value instanceof Number n ? n.intValue() : Integer.parseInt(str(value)); }
    /**
     * 从映射的指定字段读取整数，缺失时使用零。
     */
    public static int number(Map<String, Object> map, String key) { return number(map.getOrDefault(key, 0)); }
    /**
     * 只有布尔真值才返回真。
     */
    public static boolean bool(Object value) { return Boolean.TRUE.equals(value); }

    /**
     * 按键值对构建保持字段顺序的映射。
     */
    public static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    /**
     * 把 JSON 文本解析为业务映射。
     */
    public static Map<String, Object> parse(String json) {
        try { return MAPPER.readValue(json, new TypeReference<>() { }); }
        catch (JsonProcessingException error) { throw new IllegalStateException(error); }
    }

    /**
     * 把业务对象序列化为 JSON 文本，用于数据库写入。
     */
    public static String write(Object value) {
        try { return MAPPER.writeValueAsString(value); }
        catch (JsonProcessingException error) { throw new IllegalStateException(error); }
    }

    /**
     * 复制业务映射，避免响应处理修改原始状态。
     */
    public static Map<String, Object> copy(Map<String, Object> value) { return parse(write(value)); }
}
