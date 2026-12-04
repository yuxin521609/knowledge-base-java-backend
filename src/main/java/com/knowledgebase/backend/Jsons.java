package com.knowledgebase.backend;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * ?? JSON ???????????????? Map/List ????? JSONB ????
 */
public final class Jsons {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * ??????????
     */
    private Jsons() { }

    /**
     * ? JSON ???? Map?????? Map??????? 400?
     */
    public static Map<String, Object> object(Object value) {
        if (value == null) return new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) return (Map<String, Object>) map;
        throw new ApiException(400, "请求内容无效");
    }

    /**
     * ? JSON ???? List?????? List??????? 400?
     */
    public static List<Object> array(Object value) {
        if (value == null) return new ArrayList<>();
        if (value instanceof List<?> list) return (List<Object>) list;
        throw new ApiException(400, "请求内容无效");
    }

    /**
     * ????????????????????
     */
    public static String str(Object value) { return value == null ? "" : String.valueOf(value); }
    /**
     * ?????? Map ???????
     */
    public static String str(Map<String, Object> map, String key) { return str(map.get(key)); }
    /**
     * ???????????????
     */
    public static int number(Object value) { return value instanceof Number n ? n.intValue() : Integer.parseInt(str(value)); }
    /**
     * ???????????????? 0?
     */
    public static int number(Map<String, Object> map, String key) { return number(map.getOrDefault(key, 0)); }
    /**
     * ?? JSON ?? true ????
     */
    public static boolean bool(Object value) { return Boolean.TRUE.equals(value); }

    /**
     * ????????????????????
     */
    public static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    /**
     * ? JSON ??????? Map???????? JSON ?????????
     */
    public static Map<String, Object> parse(String json) {
        try { return MAPPER.readValue(json, new TypeReference<>() { }); }
        catch (JsonProcessingException error) { throw new IllegalStateException(error); }
    }

    /**
     * ????????? JSON ????? JSONB ???????
     */
    public static String write(Object value) {
        try { return MAPPER.writeValueAsString(value); }
        catch (JsonProcessingException error) { throw new IllegalStateException(error); }
    }

    /**
     * ???????????? Map??????????????
     */
    public static Map<String, Object> copy(Map<String, Object> value) { return parse(write(value)); }
}
