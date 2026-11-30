package com.ouzan.ozontest.core.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouzan.ozontest.core.AppConfig;
import com.ouzan.ozontest.core.HttpUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * NervGate 唯一网络出口。
 * 所有对 NervGate 的请求都从这里走，便于统一鉴权、日志脱敏与错误分类。
 */
@Component
public class NervGateClient {

    @Autowired
    private AppConfig config;

    // ---------- 聊天模型 ----------

    public HttpResult chat(List<Map<String, Object>> messages, boolean jsonMode, int timeoutSec) {
        JsonObject body = new JsonObject();
        body.addProperty("model", config.getReasoningModel());
        body.add("messages", JsonParser.parseString(toJson(messages)).getAsJsonArray());
        body.addProperty("temperature", 0.4);
        if (jsonMode) {
            JsonObject rf = new JsonObject();
            rf.addProperty("type", "json_object");
            body.add("response_format", rf);
        }
        return HttpUtil.postJson(NervUrls.chat(config.getReasoningBaseUrl()), body.toString(),
                config.getReasoningApiKey(), timeoutSec);
    }

    // ---------- 生图 ----------

    /**
     * 提交生图任务。
     * @param requestBody 已构造好的 JSON（含 model / prompt / image_size / aspect_ratio / n / response_format）
     * @param idempotencyKey 幂等键，重试必须复用同一个
     */
    public HttpResult submitImage(String requestBody, String idempotencyKey, int timeoutSec) {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Idempotency-Key", idempotencyKey);
        return HttpUtil.postJson(NervUrls.images(config.getImageBaseUrl()), requestBody,
                config.getImageApiKey(), timeoutSec, headers);
    }

    public HttpResult queryRequest(String requestId) {
        return HttpUtil.get(NervUrls.requestQuery(config.getImageBaseUrl(), requestId), 60, authOnly());
    }

    public HttpResult queryReceipt(String receiptId) {
        return HttpUtil.get(NervUrls.resultQuery(config.getImageBaseUrl(), receiptId), 60, authOnly());
    }

    /**
     * 按服务端下发的 poll_url / X-Nerv-Image-Poll-Url 领取结果。
     * 文档：以 /v1 开头的路径拼到站点域名，不要再拼到含 /v1 的 Base URL。
     */
    public HttpResult queryPollUrl(String pollUrl) {
        if (pollUrl == null || pollUrl.trim().isEmpty()) return null;
        String u = pollUrl.trim();
        if (u.startsWith("http")) {
            // 安全：只向原站点发送 Key，避免 poll_url 被改写成外域导致密钥泄露
            String origin = NervUrls.origin(config.getImageBaseUrl());
            if (!origin.isEmpty() && !u.startsWith(origin)) return null;
        } else {
            u = NervUrls.site(config.getImageBaseUrl(), u);
        }
        if (u.indexOf("response_format=") < 0) {
            u += (u.indexOf('?') >= 0 ? "&" : "?") + "response_format=b64_json";
        }
        return HttpUtil.get(u, 60, authOnly());
    }

    /** 公开价格目录（无需鉴权，不产生费用） */
    public HttpResult probeCatalog() {
        return HttpUtil.get(NervUrls.catalog(config.getImageBaseUrl()), 20, null);
    }

    public HttpResult download(String httpsUrl, int timeoutSec) {
        return HttpUtil.getBytes(httpsUrl, timeoutSec);
    }

    public HttpResult probeModels() {
        return HttpUtil.get(NervUrls.models(config.getImageBaseUrl()), 30, authOnly());
    }

    private Map<String, String> authOnly() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("Authorization", "Bearer " + config.getImageApiKey());
        return h;
    }

    // ---------- 错误解析 ----------

    /** 从响应体提取错误信息：兼容 {"error":{"code","message"}} 与 {"message"} */
    public static String errorMessage(HttpResult r) {
        if (r == null) return "无响应";
        if (r.hasTransportError()) return r.brief();
        String body = r.getBody();
        if (body == null || body.trim().isEmpty()) return "HTTP " + r.getStatus();
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            if (o.has("error")) {
                JsonElement err = o.get("error");
                if (err.isJsonObject()) {
                    JsonObject eo = err.getAsJsonObject();
                    String code = eo.has("code") ? eo.get("code").getAsString() : null;
                    String msg = eo.has("message") ? eo.get("message").getAsString() : null;
                    return (code == null ? "" : code + ": ") + (msg == null ? body : msg);
                }
                return err.toString();
            }
            if (o.has("message")) return o.get("message").getAsString();
        } catch (Exception ignored) {
        }
        return "HTTP " + r.getStatus() + " " + truncate(body, 200);
    }

    private static String truncate(String s, int n) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ");
        return t.length() <= n ? t : t.substring(0, n) + "...";
    }

    private String toJson(Object o) {
        return com.ouzan.ozontest.core.JSON.GSON.toJson(o);
    }

    /** 便于测试的配置访问 */
    public AppConfig config() {
        return config;
    }

    public static Map<String, Object> userMessage(String text) {
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("role", "user");
        m.put("content", text);
        return m;
    }

    public static Map<String, Object> systemMessage(String text) {
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("role", "system");
        m.put("content", text);
        return m;
    }

    public List<Map<String, Object>> emptyList() {
        return Collections.emptyList();
    }
}
