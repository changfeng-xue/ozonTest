package com.ouzan.ozontest.core;

import com.ouzan.ozontest.core.api.HttpResult;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;

import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * HTTP 工具（重构版）。
 *
 * 相比旧版：
 *  - 返回 HttpResult，保留状态码 / 响应头 / 原始字节（旧版只返回 String，无法处理 202、429、Retry-After）
 *  - 复用单例连接池（旧版每次 new 客户端，6 张图会产生 6 个连接池）
 *  - 支持自定义请求头（生图需要 Idempotency-Key）
 *  - 支持系统代理（useSystemProperties）
 */
public final class HttpUtil {

    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";

    private static final PoolingHttpClientConnectionManager CM = new PoolingHttpClientConnectionManager();

    static {
        CM.setMaxTotal(20);
        CM.setDefaultMaxPerRoute(10);
    }

    private static final CloseableHttpClient CLIENT = HttpClients.custom()
            .setConnectionManager(CM)
            .useSystemProperties()
            .build();

    private HttpUtil() {
    }

    public static HttpResult get(String url, int timeoutSec, Map<String, String> headers) {
        long start = System.currentTimeMillis();
        try {
            HttpGet get = new HttpGet(url);
            get.setHeader("User-Agent", USER_AGENT);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    get.setHeader(e.getKey(), e.getValue());
                }
            }
            get.setConfig(RequestConfig.custom()
                    .setConnectTimeout(Timeout.ofSeconds(Math.min(15, timeoutSec)))
                    .setResponseTimeout(Timeout.ofSeconds(timeoutSec))
                    .build());
            try (CloseableHttpResponse resp = CLIENT.execute(get)) {
                return toResult(resp, start);
            }
        } catch (Exception e) {
            return failure(e, start);
        }
    }

    public static HttpResult getBytes(String url, int timeoutSec) {
        return get(url, timeoutSec, null);
    }

    public static HttpResult postJson(String url, String jsonBody, String bearer, int timeoutSec) {
        return postJson(url, jsonBody, bearer, timeoutSec, null);
    }

    public static HttpResult postJson(String url, String jsonBody, String bearer,
                                      int timeoutSec, Map<String, String> headers) {
        long start = System.currentTimeMillis();
        try {
            HttpPost post = new HttpPost(url);
            post.setHeader("Content-Type", "application/json");
            post.setHeader("User-Agent", USER_AGENT);
            if (bearer != null && !bearer.isEmpty()) {
                post.setHeader("Authorization", "Bearer " + bearer);
            }
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    post.setHeader(e.getKey(), e.getValue());
                }
            }
            post.setEntity(new StringEntity(jsonBody, StandardCharsets.UTF_8));
            post.setConfig(RequestConfig.custom()
                    .setConnectTimeout(Timeout.ofSeconds(15))
                    .setResponseTimeout(Timeout.ofSeconds(timeoutSec))
                    .build());
            try (CloseableHttpResponse resp = CLIENT.execute(post)) {
                return toResult(resp, start);
            }
        } catch (Exception e) {
            return failure(e, start);
        }
    }

    private static HttpResult toResult(CloseableHttpResponse resp, long start) throws Exception {
        HttpResult r = new HttpResult();
        r.setStatus(resp.getCode());
        for (Header h : resp.getHeaders()) {
            r.getHeaders().put(h.getName(), h.getValue());
        }
        if (resp.getEntity() != null) {
            byte[] bytes = EntityUtils.toByteArray(resp.getEntity());
            r.setBytes(bytes);
            r.setBody(new String(bytes, StandardCharsets.UTF_8));
            if (resp.getEntity().getContentType() != null) {
                r.setContentType(resp.getEntity().getContentType());
            }
        }
        r.setElapsedMs(System.currentTimeMillis() - start);
        return r;
    }

    private static HttpResult failure(Exception e, long start) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String kind = "IO";
        if (root instanceof SocketTimeoutException
                || e instanceof org.apache.hc.client5.http.ConnectTimeoutException
                || e instanceof org.apache.hc.client5.http.HttpHostConnectException
                || root.getClass().getName().toLowerCase().contains("timeout")) {
            kind = "TIMEOUT";
        } else if (root instanceof java.net.ConnectException) {
            kind = "CONNECT";
        }
        return HttpResult.transportError(kind, root.getClass().getSimpleName() + ": " + root.getMessage(),
                System.currentTimeMillis() - start);
    }
}
