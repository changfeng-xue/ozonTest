package com.ouzan.ozontest.core.log;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * 日志脱敏与转义。
 *
 * 两类处理严格区分：
 *  - text/json：用于原文块，保留换行与缩进，只做凭证打码
 *  - oneLine：用于单行字段，打码 + 转义 + 截断，保证一条字段只占一行
 */
public final class LogMask {

    private LogMask() {
    }

    private static final Pattern P_SK = Pattern.compile("sk-[A-Za-z0-9_\\-]{8,}");
    private static final Pattern P_BEARER = Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9_\\-\\.]{8,}");
    private static final Pattern P_JSON_SECRET = Pattern.compile(
            "(\"(?:password|passwd|apiKey|api_key|token|access_token|secret|cookie)\"\\s*:\\s*\")[^\"]*(\")",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern P_HEADER_SECRET = Pattern.compile(
            "(?i)((?:authorization|x-api-key|api-key|set-cookie|cookie)\\s*[:=]\\s*)\\S{6,}");
    private static final Pattern P_URL_SECRET = Pattern.compile(
            "([?&](?:sign|signature|token|api_key|apikey|access_key|x-amz-signature|expires)=)[^&\\s\"]+");

    /** 原文脱敏：保留换行，用于 prompt / JSON / 堆栈块 */
    public static String text(String s) {
        if (s == null) return "";
        String out = P_SK.matcher(s).replaceAll("sk-****");
        out = P_BEARER.matcher(out).replaceAll("$1****");
        out = P_JSON_SECRET.matcher(out).replaceAll("$1****$2");
        out = P_HEADER_SECRET.matcher(out).replaceAll("$1****");
        out = P_URL_SECRET.matcher(out).replaceAll("$1***");
        return out;
    }

    /** JSON 原文脱敏（保留缩进换行，便于直接另存为 .json 查看） */
    public static String json(String s) {
        return text(s);
    }

    /** 单行字段：脱敏 + 转义 + 截断 */
    public static String oneLine(String s, int max) {
        String t = text(s);
        StringBuilder sb = new StringBuilder(t.length() + 8);
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        String out = sb.toString();
        if (out.length() <= max) return out;
        return out.substring(0, max) + "…(+" + (out.length() - max) + " chars)";
    }

    /**
     * 按 UTF-8 字节上限截断，且回退到字符边界，避免中文/俄文被切成乱码。
     */
    public static String cutUtf8(String s, int maxBytes) {
        if (s == null) return "";
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length <= maxBytes) return s;
        int cut = maxBytes;
        while (cut > 0 && (b[cut] & 0xC0) == 0x80) {
            cut--;
        }
        return new String(b, 0, cut, StandardCharsets.UTF_8);
    }

    /** sha1 前 8 位，用于快速比对「内容有没有变」 */
    public static String sha1(String s) {
        if (s == null) return "-";
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "-";
        }
    }
}
