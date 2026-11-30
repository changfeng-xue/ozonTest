package com.ouzan.ozontest.core.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouzan.ozontest.core.AppConfig;
import com.ouzan.ozontest.core.CallLogService;
import com.ouzan.ozontest.core.api.HttpResult;
import com.ouzan.ozontest.core.api.NervGateClient;
import com.ouzan.ozontest.core.log.LogEvent;
import com.ouzan.ozontest.core.log.LogSteps;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 聊天模型服务：负责调用、JSON 保障、修复重试与降级判断。
 * 具体业务语义（理解/文案/规划/自检）由调用方决定，此处只做通用能力。
 */
@Service
public class LlmService {

    @Autowired
    private NervGateClient client;

    @Autowired
    private AppConfig config;

    @Autowired
    private CallLogService logs;

    public boolean available() {
        return config.hasReasoning();
    }

    /** 通用 JSON 调用的返回包装 */
    public static class LlmResult<T> {
        public T value;
        public boolean ok;
        public String engine = "template";
        public long elapsedMs;
        public String error;
        public int promptTokens;
        public int completionTokens;
        /** 模型原始输出（修复轮取修复后的内容），用于落盘排查 */
        public String raw;
        /** 是否使用了 response_format=json_object */
        public boolean jsonModeUsed = true;
        /** 是否走了 JSON 修复轮 */
        public boolean repaired;
        /** 调用标签：understand / plan / copy / check */
        public String label = "llm";

        public static <T> LlmResult<T> fail(String error, long ms) {
            LlmResult<T> r = new LlmResult<T>();
            r.ok = false;
            r.error = error;
            r.elapsedMs = ms;
            return r;
        }
    }

    /** 保留原有三参签名，label 记为 llm */
    public <T> LlmResult<T> chatJson(String system, String user, Class<T> type) {
        return chatJson("llm", system, user, type);
    }

    /**
     * 带标签的调用：出口统一记录 system / user / 原始返回 全文，便于排查「为什么产出 UNKNOWN」。
     * 全文是否落盘受 LOG_BODY 控制，关闭时只记长度与结果。
     */
    public <T> LlmResult<T> chatJson(String label, String system, String user, Class<T> type) {
        long t0 = System.currentTimeMillis();
        LlmResult<T> r;
        try {
            r = doChatJson(system, user, type);
        } catch (RuntimeException e) {
            r = LlmResult.fail("内部异常：" + e, System.currentTimeMillis() - t0);
        }
        r.label = label;

        LogEvent ev = logs.begin(stepOf(label), "llm." + label)
                .status(r.ok ? "OK" : "ERR")
                .ms(r.elapsedMs)
                .f("llm.label", label)
                .f("llm.engine", r.engine)
                .f("llm.jsonMode", r.jsonModeUsed)
                .f("llm.repaired", r.repaired)
                .f("llm.tokens", "prompt:" + r.promptTokens + "/completion:" + r.completionTokens)
                .f("llm.chars", "system:" + len(system) + "/user:" + len(user) + "/raw:" + len(r.raw))
                .f("llm.degrade", r.ok ? "" : r.error)
                .detail(r.ok ? "LLM 调用成功（" + label + "）" : "LLM 调用失败：" + r.error);
        if (config.isLogBody()) {
            int max = config.getLogMaxBlockBytes();
            ev.block("llm." + label + ".system", system, max);
            ev.block("llm." + label + ".user", user, max);
            ev.block("llm." + label + ".raw", r.raw, max);
        }
        logs.event(ev);
        return r;
    }

    private static String stepOf(String label) {
        if ("understand".equals(label)) return LogSteps.UNDERSTAND;
        if ("plan".equals(label)) return LogSteps.PLAN;
        if ("copy".equals(label)) return LogSteps.COPY;
        if ("check".equals(label)) return LogSteps.CHECK;
        return LogSteps.SYS;
    }

    private static int len(String s) {
        return s == null ? 0 : s.length();
    }

    /**
     * 调用模型并要求返回严格 JSON，解析为指定类型。
     * 失败策略：先带 response_format 尝试 → 不支持则去掉再试 → 仍失败带错误信息修复一次 → 返回失败（由调用方降级）。
     */
    private <T> LlmResult<T> doChatJson(String system, String user, Class<T> type) {
        long start = System.currentTimeMillis();
        LlmResult<T> result = new LlmResult<T>();
        if (!available()) {
            return LlmResult.fail("未配置 REASONING_API_KEY", 0);
        }

        List<Map<String, Object>> messages = new ArrayList<Map<String, Object>>();
        messages.add(NervGateClient.systemMessage(system));
        messages.add(NervGateClient.userMessage(user));

        // 第一次：带 json_object
        HttpResult r = client.chat(messages, true, 120);
        boolean jsonModeSupported = true;
        if (r.getStatus() == 400) {
            // 可能不支持 response_format，去掉重试一次
            jsonModeSupported = false;
            r = client.chat(messages, false, 120);
        }

        if (r.hasTransportError()) {
            return LlmResult.fail("网络错误：" + r.getErrorMessage(), System.currentTimeMillis() - start);
        }
        if (!r.is2xx()) {
            return LlmResult.fail("HTTP " + r.getStatus() + "：" + NervGateClient.errorMessage(r),
                    System.currentTimeMillis() - start);
        }

        String content = extractContent(r.getBody());
        if (content == null || content.trim().isEmpty()) {
            return LlmResult.fail("模型返回空内容", System.currentTimeMillis() - start);
        }
        fillUsage(result, r.getBody());
        result.raw = content;
        result.jsonModeUsed = jsonModeSupported;

        try {
            T value = JsonContract.parseOrThrow(content, type);
            result.value = value;
            result.ok = true;
            result.engine = "llm:" + config.getReasoningModel() + (jsonModeSupported ? "" : "(no-json-mode)");
            result.elapsedMs = System.currentTimeMillis() - start;
            return result;
        } catch (Exception first) {
            // 修复重试一次：把原输出与错误一起发回
            List<Map<String, Object>> repair = new ArrayList<Map<String, Object>>();
            repair.add(NervGateClient.systemMessage(
                    "你是 JSON 修复器。只输出修复后的合法 JSON 对象，不要任何解释，不要代码围栏。内容不得改变，只修正格式。"));
            repair.add(NervGateClient.userMessage(
                    "目标结构类型：" + type.getSimpleName()
                            + "\n校验错误：" + first.getMessage()
                            + "\n原始输出：\n" + content
                            + "\n\n请输出修复后的 JSON。"));
            HttpResult r2 = client.chat(repair, true, 90);
            if (r2.is2xx()) {
                String content2 = extractContent(r2.getBody());
                try {
                    T value2 = JsonContract.parseOrThrow(content2, type);
                    result.value = value2;
                    result.ok = true;
                    result.engine = "llm:" + config.getReasoningModel() + "(repaired)";
                    result.elapsedMs = System.currentTimeMillis() - start;
                    // 修复轮只替换 raw，不再重复落一份原始输出
                    result.raw = content2;
                    result.repaired = true;
                    return result;
                } catch (Exception second) {
                    result.raw = content2;
                    return LlmResult.fail("JSON 解析两次失败：" + second.getMessage(),
                            System.currentTimeMillis() - start);
                }
            }
            return LlmResult.fail("修复请求失败：" + NervGateClient.errorMessage(r2),
                    System.currentTimeMillis() - start);
        }
    }

    /** 从 OpenAI 兼容响应中取 message.content */
    private String extractContent(String body) {
        if (body == null) return null;
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            JsonArray choices = o.getAsJsonArray("choices");
            if (choices == null || choices.size() == 0) return null;
            JsonObject c0 = choices.get(0).getAsJsonObject();
            JsonElement msg = c0.get("message");
            if (msg != null && msg.isJsonObject()) {
                JsonElement content = msg.getAsJsonObject().get("content");
                if (content != null && content.isJsonPrimitive()) {
                    return content.getAsString();
                }
                if (content != null && content.isJsonArray()) {
                    StringBuilder sb = new StringBuilder();
                    for (JsonElement part : content.getAsJsonArray()) {
                        if (part.isJsonObject()) {
                            JsonElement t = part.getAsJsonObject().get("text");
                            if (t != null) sb.append(t.getAsString());
                        }
                    }
                    return sb.toString();
                }
            }
            JsonElement text = c0.get("text");
            if (text != null && text.isJsonPrimitive()) return text.getAsString();
        } catch (Exception ignored) {
        }
        return null;
    }

    private void fillUsage(LlmResult<?> result, String body) {
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            JsonObject usage = o.has("usage") ? o.getAsJsonObject("usage") : null;
            if (usage != null) {
                result.promptTokens = usage.has("prompt_tokens") ? usage.get("prompt_tokens").getAsInt() : 0;
                result.completionTokens = usage.has("completion_tokens") ? usage.get("completion_tokens").getAsInt() : 0;
            }
        } catch (Exception ignored) {
        }
    }
}
