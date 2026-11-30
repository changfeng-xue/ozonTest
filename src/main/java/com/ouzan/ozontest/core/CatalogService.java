package com.ouzan.ozontest.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouzan.ozontest.core.api.HttpResult;
import com.ouzan.ozontest.core.api.NervGateClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 读取 NervGate 实时公开价格目录，用于真实成本估算。
 *
 * 官方说明：档位与价格应读取实时公开目录，个人报价以账户为准。
 * 目录接口是站点接口（/api/v1/nerv-images/catalog/public），无需鉴权、不产生费用。
 * 目录不可用时回退到配置里的兜底单价，保证页面始终能显示估算值。
 */
@Service
public class CatalogService {

    /** 报价结果 */
    public static class Quote {
        public double unitPrice;
        public String currency = "CNY";
        public String tier;
        public boolean available = true;
        public boolean fromCatalog;
        public String note = "";

        public String describe() {
            return String.format("%.4f %s/张（%s，%s）", unitPrice, currency, tier,
                    fromCatalog ? "实时目录" : "配置兜底");
        }
    }

    @Autowired
    private AppConfig config;

    @Autowired
    private NervGateClient client;

    private volatile JsonObject cached;
    private volatile long cachedAt;
    private static final long TTL_MS = 10 * 60 * 1000L;

    private synchronized JsonObject catalog() {
        long now = System.currentTimeMillis();
        if (cached != null && now - cachedAt < TTL_MS) return cached;
        try {
            HttpResult r = client.probeCatalog();
            if (r.is2xx() && r.getBody() != null) {
                JsonObject root = JsonParser.parseString(r.getBody()).getAsJsonObject();
                JsonElement data = root.get("data");
                if (data != null && data.isJsonObject()) {
                    cached = data.getAsJsonObject();
                    cachedAt = now;
                }
            }
        } catch (Exception ignored) {
        }
        return cached;
    }

    /** 查询指定型号 + 档位的真实单价；目录不可用则回退配置兜底价 */
    public Quote quote(String model, String tier) {
        Quote q = new Quote();
        q.tier = tier;
        q.unitPrice = config.estimatedCostPerImage();
        q.fromCatalog = false;
        try {
            JsonObject data = catalog();
            if (data == null) {
                q.note = "价格目录不可用，使用配置兜底单价";
                return q;
            }
            JsonArray offers = data.getAsJsonArray("offers");
            if (offers == null) return q;
            for (JsonElement el : offers) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                String m = opt(o, "model");
                if (m == null) m = opt(o, "canonical_model");
                if (m == null || !m.equalsIgnoreCase(model)) continue;

                q.available = !"false".equalsIgnoreCase(opt(o, "available"))
                        && !"false".equalsIgnoreCase(opt(o, "enabled"));
                String currency = opt(o, "currency");
                if (currency != null) q.currency = currency;

                JsonArray tiers = o.getAsJsonArray("tiers");
                if (tiers == null) break;
                Double exact = null;
                Double first = null;
                for (JsonElement te : tiers) {
                    if (!te.isJsonObject()) continue;
                    JsonObject t = te.getAsJsonObject();
                    String id = opt(t, "id");
                    String price = opt(t, "effective_unit_price");
                    if (price == null) continue;
                    double v;
                    try {
                        v = Double.parseDouble(price);
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    if (first == null) first = v;
                    if (tier != null && tier.equalsIgnoreCase(id)) {
                        exact = v;
                        break;
                    }
                }
                if (exact != null) {
                    q.unitPrice = exact;
                    q.fromCatalog = true;
                } else if (first != null) {
                    q.unitPrice = first;
                    q.fromCatalog = true;
                    q.note = "目录中无 " + tier + " 档位，取该型号最低档单价";
                }
                if (!q.available) {
                    q.note = "目录显示该型号当前不可用（渠道可能缺失）";
                }
                return q;
            }
            q.note = "目录中未找到型号 " + model + "，使用配置兜底单价";
        } catch (Exception e) {
            q.note = "价格目录解析失败，使用配置兜底单价";
        }
        return q;
    }

    public Quote quoteConfigured() {
        return quote(config.getImageModel(), config.getImageSize());
    }

    private static String opt(JsonObject o, String key) {
        JsonElement el = o == null ? null : o.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        return el.getAsString();
    }
}
