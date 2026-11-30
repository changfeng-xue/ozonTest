package com.ouzan.ozontest.core.api;

import java.util.HashMap;
import java.util.Map;

/**
 * HTTP 调用结果载体。
 * 必须保留状态码、响应头（Retry-After 等）与原始字节，才能正确区分
 * 202 处理中 / 401 鉴权失败 / 402 余额不足 / 429 限流 / 503 服务不可用。
 */
public class HttpResult {

    private int status;
    private String body;
    private byte[] bytes;
    private String contentType;
    private final Map<String, String> headers = new HashMap<String, String>();
    private long elapsedMs;
    /** 传输层错误类型：TIMEOUT / CONNECT / IO / null */
    private String errorKind;
    private String errorMessage;

    public static HttpResult transportError(String kind, String message, long elapsedMs) {
        HttpResult r = new HttpResult();
        r.status = -1;
        r.errorKind = kind;
        r.errorMessage = message;
        r.elapsedMs = elapsedMs;
        return r;
    }

    public boolean is2xx() { return status >= 200 && status < 300; }
    public boolean isTimeout() { return "TIMEOUT".equals(errorKind); }
    public boolean hasTransportError() { return errorKind != null; }

    public String header(String name) {
        if (name == null) return null;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    public int getStatus() { return status; }
    public void setStatus(int status) { this.status = status; }

    public String getBody() { return body; }
    public void setBody(String body) { this.body = body; }

    public byte[] getBytes() { return bytes; }
    public void setBytes(byte[] bytes) { this.bytes = bytes; }

    public String getContentType() { return contentType; }
    public void setContentType(String contentType) { this.contentType = contentType; }

    public Map<String, String> getHeaders() { return headers; }

    public long getElapsedMs() { return elapsedMs; }
    public void setElapsedMs(long elapsedMs) { this.elapsedMs = elapsedMs; }

    public String getErrorKind() { return errorKind; }
    public String getErrorMessage() { return errorMessage; }

    /** 简短状态描述，用于日志与错误提示 */
    public String brief() {
        if (hasTransportError()) {
            return errorKind + ": " + errorMessage;
        }
        String b = body == null ? "" : body.replaceAll("\\s+", " ");
        if (b.length() > 200) b = b.substring(0, 200) + "...";
        return "HTTP " + status + " " + b;
    }
}
