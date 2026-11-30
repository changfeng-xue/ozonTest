package com.ouzan.ozontest.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouzan.ozontest.core.api.HttpResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 商品数据采集服务。
 *
 * 三种来源，**输出统一为官方浏览器插件的 16 字段 schema**：
 *  1. sample：内置示例数据（本身即为插件导出格式）
 *  2. import：官方浏览器插件导出的 JSON（原样透传）
 *  3. auto  ：直接抓取商品详情页，再按插件 schema 组装
 *
 * 统一格式的意义：下游 CollectParser 只有一套解析逻辑，
 * 三种来源解析后的 ProductFacts 完全同构，不会出现「导入能识别、抓取识别不了」。
 *
 * 关于 auto 的诚实边界：1688 详情页有反爬（punish 页），纯 HTTP 请求常常拿不到数据。
 * 因此结构保证齐全，但字段值只能「抓到什么填什么」，拿不到的一律留空容器，不编造。
 */
@Service
public class CollectorService {

    public static final String ERR_BLOCKED = "FETCH_BLOCKED";
    public static final String ERR_TIMEOUT = "FETCH_TIMEOUT";
    public static final String ERR_EMPTY = "FETCH_EMPTY";

    private static final Pattern OFFER_ID = Pattern.compile("/offer/(\\d{5,20})\\.html");
    private static final Pattern IMG_URL = Pattern.compile(
            "https?://[^\"'\\\\\\s<>()]+?\\.(?:jpg|jpeg|png|webp)", Pattern.CASE_INSENSITIVE);
    private static final int MAX_IMAGES = 20;
    private static final int MAX_DETAIL_IMAGES = 30;
    private static final int MAX_WALK_NODES = 20000;

    @Autowired
    private SampleProductData sampleData;

    // ==================== 自动抓取 ====================

    /**
     * 自动抓取：成功时返回**与官方插件完全一致**的 16 字段 JSON；
     * 失败时返回 {"ok":false,...}，由调用方决定是否提示改用插件导入。
     */
    public String collectFromUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return error("NO_URL", "未提供商品链接");
        }
        String offerId = extractOfferId(url);
        if (offerId == null) {
            return error("BAD_URL", "无法从链接中识别商品 ID，链接应形如 https://detail.1688.com/offer/123456789.html");
        }

        HttpResult r = HttpUtil.getBytes(url, 20);
        if (r.hasTransportError()) {
            String kind = r.isTimeout() ? ERR_TIMEOUT : "FETCH_ERROR";
            return error(kind, "抓取失败：" + r.getErrorMessage());
        }
        if (!r.is2xx()) {
            return error("HTTP_" + r.getStatus(), "抓取失败：HTTP " + r.getStatus());
        }
        String html = r.getBody();
        if (html == null || html.length() < 5000) {
            return error(ERR_BLOCKED,
                    "页面被 1688 反爬拦截（返回 " + (html == null ? 0 : html.length())
                            + " 字节的验证页），需要登录/滑块验证。请使用官方浏览器插件采集后导入 JSON。");
        }
        if (isPunishPage(html)) {
            return error(ERR_BLOCKED, "页面要求人机验证（punish 页），程序无法继续抓取。请使用官方插件导出 JSON 后导入。");
        }

        return buildPluginSchema(url, offerId, html);
    }

    /**
     * 把抓到的 HTML 组装成插件 schema。
     * 16 个键全部出现，值按「能取到就填、取不到给空容器」处理。
     */
    private String buildPluginSchema(String url, String offerId, String html) {
        JsonObject inline = findInlineJson(html);

        Map<String, String> attrs = new LinkedHashMap<String, String>();
        List<JsonObject> skuObjects = new ArrayList<JsonObject>();
        double[] price = new double[]{Double.NaN, Double.NaN};
        String[] meta = new String[1]; // 0: categoryId
        if (inline != null) {
            walk(inline, attrs, skuObjects, price, meta, new int[]{0}, 0);
        }

        // 图片：HTML 里的 1688 CDN 图，去重后前 20 张作主图，其余作详情图
        List<String> images = new ArrayList<String>();
        List<String> detailImages = new ArrayList<String>();
        for (String u : extractImages(html)) {
            if (images.size() < MAX_IMAGES) {
                images.add(u);
            } else if (detailImages.size() < MAX_DETAIL_IMAGES) {
                detailImages.add(u);
            }
        }

        JsonObject o = new JsonObject();
        o.addProperty("offerId", offerId);
        o.addProperty("sourcePlatform", platformOf(url));
        o.addProperty("sourceUrl", canonicalUrl(url, offerId));
        o.addProperty("collectedAt", isoNow());
        o.addProperty("productName", cleanTitle(extract(html, "<title>", "</title>")));

        // 价格：只在内联数据里确实找到时才填，找不到给 null（不猜）
        if (!Double.isNaN(price[0])) {
            o.addProperty("priceMinCny", price[0]);
            o.addProperty("priceMaxCny", Double.isNaN(price[1]) ? price[0] : price[1]);
        } else {
            o.add("priceMinCny", null);
            o.add("priceMaxCny", null);
        }

        o.add("images", toArray(images));
        o.add("detailImages", toArray(detailImages));
        o.add("skuList", buildSkuList(skuObjects));

        // description 用插件同款「键: 值\n」文本承载属性，解析器可直接复用同一条路径
        o.addProperty("description", joinAttributes(attrs));

        JsonObject cat = new JsonObject();
        cat.addProperty("categoryId", meta[0] == null ? "" : meta[0]);
        o.add("sourceCategory", cat);

        o.add("weight_g", null);
        o.addProperty("packageSize", "");
        o.add("packageDimensions", null);

        JsonObject ev = new JsonObject();
        ev.add("weight_g", null);
        ev.addProperty("packageSize", "");
        ev.add("packageDimensions", null);
        ev.addProperty("descSource", attrs.isEmpty() ? "html-title-only" : "html-inline-json");
        ev.addProperty("htmlBytes", html.length());
        ev.addProperty("inlineDataFound", inline != null);
        ev.addProperty("attributeCount", attrs.size());
        ev.addProperty("skuCount", skuObjects.size());
        o.add("rawEvidence", ev);

        return JSON.pretty(o);
    }

    // ==================== 插件 JSON 导入 ====================

    /** 导入插件导出的 JSON，做基础合法性校验 */
    public String importJson(String pluginJson) {
        if (pluginJson == null || pluginJson.trim().isEmpty()) {
            return error("EMPTY_JSON", "导入内容为空");
        }
        String t = pluginJson.trim();
        if (!t.startsWith("{") && !t.startsWith("[")) {
            return error("BAD_JSON", "导入内容不是合法 JSON（应以 { 或 [ 开头）");
        }
        try {
            JsonParser.parseString(t);
        } catch (Exception e) {
            return error("BAD_JSON", "JSON 解析失败：" + e.getMessage());
        }
        return t;
    }

    public String collectSample() {
        return sampleData.sampleJson();
    }

    // ==================== HTML 解析工具 ====================

    /** 从链接里取 offerId：/offer/(\d+).html；取不到返回 null */
    public static String extractOfferId(String url) {
        if (url == null) return null;
        Matcher m = OFFER_ID.matcher(url);
        if (m.find()) return m.group(1);
        Matcher n = Pattern.compile("(\\d{9,20})").matcher(url);
        return n.find() ? n.group(1) : null;
    }

    private static boolean isPunishPage(String html) {
        return html.contains("_____tmd_____") || html.contains("punish") || html.contains("nocaptcha")
                || html.contains("x5sec") || html.contains("captcha");
    }

    /** 在各候选全局变量上找内联 JSON，并做花括号配对截取 */
    private JsonObject findInlineJson(String html) {
        String[] markers = {"__INIT_DATA__", "__GLOBAL_DATA", "globalData", "__INIT_DATA", "window.context"};
        for (String marker : markers) {
            int idx = 0;
            int tries = 0;
            while (idx >= 0 && tries++ < 12) {
                idx = html.indexOf(marker, idx);
                if (idx < 0) break;
                int brace = html.indexOf('{', idx + marker.length());
                if (brace > 0 && brace - (idx + marker.length()) <= 60) {
                    String sub = balanced(html, brace);
                    if (sub != null && sub.length() > 200) {
                        try {
                            JsonElement el = JsonParser.parseString(sub);
                            if (el.isJsonObject()) return el.getAsJsonObject();
                        } catch (Exception ignored) {
                            // 继续找下一个候选
                        }
                    }
                }
                idx += marker.length();
            }
        }
        return null;
    }

    /** 从 start 处的 '{' 开始做花括号配对，正确跳过字符串与转义 */
    private static String balanced(String s, int start) {
        int depth = 0;
        boolean inStr = false;
        char quote = 0;
        boolean esc = false;
        int max = Math.min(s.length(), start + 4000000);
        for (int i = start; i < max; i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (esc) {
                    esc = false;
                } else if (c == '\\') {
                    esc = true;
                } else if (c == quote) {
                    inStr = false;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                inStr = true;
                quote = c;
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) return s.substring(start, i + 1);
            }
        }
        return null;
    }

    /** 递归遍历内联 JSON：收集属性键值对、SKU 对象、价格区间、类目 */
    private void walk(JsonElement el, Map<String, String> attrs, List<JsonObject> skus,
                      double[] price, String[] meta, int[] budget, int depth) {
        if (el == null || depth > 14 || budget[0] > MAX_WALK_NODES) return;
        budget[0]++;

        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();

            String n = str(o, "name", "attrName", "propName", "skuPropName");
            String v = str(o, "value", "attrValue", "propValue", "skuPropValue");
            if (n != null && v != null && n.length() <= 24 && v.length() <= 300
                    && !n.equals(v) && !looksLikeId(n)) {
                if (!attrs.containsKey(n)) attrs.put(n, v);
            }

            if (str(o, "skuId", "_skuId") != null && skus.size() < 500) {
                skus.add(o);
            }
            collectPrice(o, price);
            if (meta[0] == null) {
                String cid = str(o, "categoryId", "catId");
                if (cid != null && cid.matches("\\d{1,12}")) meta[0] = cid;
            }

            for (Map.Entry<String, JsonElement> e : o.entrySet()) {
                walk(e.getValue(), attrs, skus, price, meta, budget, depth + 1);
            }
        } else if (el.isJsonArray()) {
            for (JsonElement it : el.getAsJsonArray()) {
                walk(it, attrs, skus, price, meta, budget, depth + 1);
            }
        }
    }

    private void collectPrice(JsonObject o, double[] price) {
        String[] keys = {"price", "salePrice", "purchasePrice", "skuPrice", "minPrice", "maxPrice", "finalPrice"};
        for (String k : keys) {
            JsonElement e = o.get(k);
            if (e == null || !e.isJsonPrimitive()) continue;
            double d;
            try {
                d = Double.parseDouble(e.getAsString().replaceAll("[^0-9.]", ""));
            } catch (Exception ex) {
                continue;
            }
            if (d <= 0 || d > 1000000) continue;
            if (Double.isNaN(price[0]) || d < price[0]) price[0] = d;
            if (Double.isNaN(price[1]) || d > price[1]) price[1] = d;
        }
    }

    private static boolean looksLikeId(String s) {
        return s.matches("[A-Za-z0-9_]{16,}") || s.matches("\\d{6,}");
    }

    private JsonArray buildSkuList(List<JsonObject> skuObjects) {
        JsonArray arr = new JsonArray();
        Set<String> seen = new LinkedHashSet<String>();
        for (JsonObject so : skuObjects) {
            String skuId = str(so, "skuId", "_skuId");
            if (skuId == null || !seen.add(skuId)) continue;
            String name = str(so, "name", "skuName", "specDesc", "specAttrs");
            if (name == null) name = skuId;
            String specDesc = str(so, "specDesc");

            JsonObject s = new JsonObject();
            s.addProperty("name", name);
            s.addProperty("specDesc", specDesc == null ? name : specDesc);

            JsonElement p = so.get("purchasePrice") != null ? so.get("purchasePrice") : so.get("price");
            numberOrNull(s, "purchasePrice", p);

            JsonElement st = so.get("stock") != null ? so.get("stock") : so.get("quantity");
            numberOrNull(s, "stock", st);

            s.addProperty("specId", str(so, "specId") == null ? "" : str(so, "specId"));
            s.addProperty("_skuId", skuId);
            s.add("_weight_g", null);
            s.add("_dimensions", null);
            String img = str(so, "_skuImage", "skuImage", "image", "imageUrl");
            s.addProperty("_skuImage", img == null ? "" : img);
            arr.add(s);
        }
        return arr;
    }

    private static void numberOrNull(JsonObject target, String key, JsonElement src) {
        if (src != null && src.isJsonPrimitive()) {
            String digits = src.getAsString().replaceAll("[^0-9.]", "");
            if (!digits.isEmpty()) {
                try {
                    target.addProperty(key, Double.valueOf(digits));
                    return;
                } catch (Exception ignored) {
                    // 落到 null
                }
            }
        }
        target.add(key, null);
    }

    /** 把属性 Map 拼成插件同款多行「键: 值」文本 */
    private static String joinAttributes(Map<String, String> attrs) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : attrs.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append(": ").append(e.getValue());
        }
        return sb.toString();
    }

    private static JsonArray toArray(List<String> items) {
        JsonArray arr = new JsonArray();
        for (String s : items) arr.add(s);
        return arr;
    }

    /** 从 HTML 里提取图片 URL，按出现顺序去重 */
    private static List<String> extractImages(String html) {
        List<String> out = new ArrayList<String>();
        Set<String> seen = new LinkedHashSet<String>();
        Matcher m = IMG_URL.matcher(html);
        while (m.find() && out.size() < MAX_IMAGES + MAX_DETAIL_IMAGES) {
            String u = m.group();
            if (seen.add(u)) out.add(u);
        }
        return out;
    }

    private static String platformOf(String url) {
        if (url == null) return "unknown";
        String u = url.toLowerCase();
        if (u.contains("1688.com") || u.contains("alibaba.com")) return "1688";
        return "other";
    }

    /** 去掉追踪参数，统一成标准详情页链接 */
    private static String canonicalUrl(String url, String offerId) {
        if (url != null && url.contains("1688.com")) {
            return "https://detail.1688.com/offer/" + offerId + ".html";
        }
        return url;
    }

    /** 清洗标题：去掉站名后缀与多余空白 */
    private static String cleanTitle(String raw) {
        if (raw == null) return "";
        String t = raw.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"");
        t = t.replaceAll("[\\r\\n\\t]+", " ").trim();
        t = t.replaceAll("\\s*[-_|]\\s*阿里巴巴.*$", "");
        t = t.replaceAll("\\s*[-_|]\\s*1688\\.com.*$", "");
        return t.trim();
    }

    private static String isoNow() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'");
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static String str(JsonObject o, String... keys) {
        for (String k : keys) {
            JsonElement e = o.get(k);
            if (e != null && e.isJsonPrimitive()) {
                String s = e.getAsString();
                if (s != null && !s.trim().isEmpty()) return s.trim();
            }
        }
        return null;
    }

    private String error(String code, String message) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", code);
        o.addProperty("message", message);
        return o.toString();
    }

    private static String extract(String html, String start, String end) {
        int s = html.indexOf(start);
        if (s < 0) return "";
        s += start.length();
        int e = html.indexOf(end, s);
        if (e < 0) return "";
        return html.substring(s, e).trim();
    }
}
