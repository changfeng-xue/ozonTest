package com.ouzan.ozontest.core.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouzan.ozontest.core.JSON;

/**
 * JSON 契约工具：从模型输出中稳定地取出 JSON 对象。
 *
 * 模型常见问题：包了 ```json 围栏、前后加解释文字、返回数组而非对象。
 * 这里统一容错，避免整条链路因格式问题失败。
 */
public final class JsonContract {

    private JsonContract() {
    }

    /** 从原始输出中提取 JSON 文本 */
    public static String extract(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        // 去掉 markdown 围栏
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            if (nl > 0) s = s.substring(nl + 1);
            int fence = s.lastIndexOf("```");
            if (fence > 0) s = s.substring(0, fence);
            s = s.trim();
        }
        if (s.startsWith("{") && s.endsWith("}")) {
            return s;
        }
        // 截取首个 { 到末个 }
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return s.substring(start, end + 1);
        }
        return null;
    }

    public static <T> T parseOrThrow(String raw, Class<T> type) {
        String json = extract(raw);
        if (json == null) {
            throw new LlmFormatException("模型未返回 JSON。原始输出前 300 字：" + head(raw));
        }
        try {
            return JSON.GSON.fromJson(json, type);
        } catch (Exception e) {
            throw new LlmFormatException("JSON 结构不匹配：" + e.getMessage() + "；内容前 300 字：" + head(json));
        }
    }

    /** 宽松解析为 JsonObject，供结构校验 */
    public static JsonObject parseObject(String raw) {
        String json = extract(raw);
        if (json == null) return null;
        try {
            JsonElement el = JsonParser.parseString(json);
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static JsonArray getArray(JsonObject o, String... keys) {
        if (o == null) return null;
        for (String k : keys) {
            JsonElement el = o.get(k);
            if (el != null && el.isJsonArray()) return el.getAsJsonArray();
        }
        return null;
    }

    public static String getString(JsonObject o, String key, String def) {
        if (o == null) return def;
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull()) return def;
        if (el.isJsonPrimitive()) return el.getAsString();
        return def;
    }

    private static String head(String s) {
        if (s == null) return "";
        return s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }

    /** 格式不符合契约 */
    public static class LlmFormatException extends RuntimeException {
        public LlmFormatException(String message) {
            super(message);
        }
    }

    public static String toJson(Object o) {
        return new Gson().toJson(o);
    }
}
