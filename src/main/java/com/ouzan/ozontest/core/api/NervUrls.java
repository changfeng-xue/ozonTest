package com.ouzan.ozontest.core.api;

/**
 * URL 拼接工具。
 * NervGate 的 Base URL 已含 /v1，若直接拼 "/v1/images/..." 会得到 /v1/v1/... 返回 404。
 * 这里统一做去重处理，启动时可打印实际拼出的 URL 供核对。
 */
public final class NervUrls {

    private NervUrls() {
    }

    /** base 去尾斜杠；若 base 已以 /v1 结尾而 path 又以 /v1 开头，剥掉 path 的 /v1 */
    public static String join(String base, String path) {
        if (base == null) base = "";
        String b = base.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        String p = path == null ? "" : path.trim();
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        if (b.endsWith("/v1") && p.startsWith("/v1/")) {
            p = p.substring(3);
        }
        return b + p;
    }

    public static String images(String base) {
        return join(base, "/images/generations");
    }

    public static String edits(String base) {
        return join(base, "/images/edits");
    }

    public static String chat(String base) {
        return join(base, "/chat/completions");
    }

    public static String models(String base) {
        return join(base, "/models");
    }

    /**
     * 取站点根地址（去掉 /v1 及其后路径）。
     * 站内管理/目录接口形如 https://host/api/v1/...，不能拼到含 /v1 的 Base URL 上。
     */
    public static String origin(String base) {
        if (base == null) return "";
        String b = base.trim();
        int i = b.indexOf("/v1");
        if (i > 0) b = b.substring(0, i);
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        return b;
    }

    /** 站点级接口（如公开目录），path 以 / 开头 */
    public static String site(String base, String path) {
        return origin(base) + (path.startsWith("/") ? path : "/" + path);
    }

    /** 公开价格目录（站点接口，不是 /v1 网关接口） */
    public static String catalog(String base) {
        return site(base, "/api/v1/nerv-images/catalog/public");
    }

    public static String requestQuery(String base, String requestId) {
        return join(base, "/images/requests/" + requestId) + "?response_format=b64_json";
    }

    public static String resultQuery(String base, String receiptId) {
        return join(base, "/images/results/" + receiptId) + "?response_format=b64_json";
    }
}
