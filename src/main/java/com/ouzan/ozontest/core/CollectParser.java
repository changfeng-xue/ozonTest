package com.ouzan.ozontest.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouzan.ozontest.core.model.ProductFacts;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 采集数据归一化：把示例数据 / 官方插件导出 / 自动抓取的结果统一解析成 ProductFacts。
 *
 * 设计原则：
 *  - 属性进通用容器 attributes（任意品类），不再只认保温杯字段
 *  - 容忍结构差异：attributes 可能是对象 / [{name,value}] 数组；description 可能是多行「键: 值」
 *  - 字段缺失不抛异常，而是记入 missingFacts
 *  - 包装尺寸不当作本体尺寸（含「包装」的键直接跳过并标记）
 *  - 同时产出「字段识别报告」，让日志能一眼看出 schema 是否匹配
 */
@Component
public class CollectParser {

    /** 多行「键: 值」：键 1-24 字符，半角/全角冒号都认，只按第一个冒号切分 */
    private static final Pattern KV = Pattern.compile("^\\s*([^:：]{1,24})\\s*[:：]\\s*(.*)$");
    private static final int MAX_DESC_LINES = 80;
    private static final int MAX_ATTRS = 80;
    private static final int MAX_IMAGES = 12;

    /** 解析结果 + 识别报告 */
    public static class Parsed {
        public ProductFacts facts;
        public CollectSchemaReport schema;
    }

    /** 只有事实，不关心诊断（保持原有调用方式可用） */
    public ProductFacts parse(String json) {
        return parseWithSchema(json).facts;
    }

    public Parsed parseWithSchema(String json) {
        ProductFacts facts = new ProductFacts();
        CollectSchemaReport sr = new CollectSchemaReport();
        Parsed out = new Parsed();
        out.facts = facts;
        out.schema = sr;

        if (json == null || json.trim().isEmpty()) {
            facts.markMissing("数据为空", "未获得任何采集数据");
            sr.hint = "EMPTY_INPUT";
            return out;
        }
        JsonObject root;
        try {
            root = JsonParser.parseString(json).getAsJsonObject();
        } catch (Exception e) {
            facts.markMissing("JSON 解析失败", "采集数据不是合法 JSON 或根节点不是对象：" + e.getMessage());
            facts.title = "（无法解析）";
            sr.hint = "BAD_JSON: 根节点必须是对象 { }，数组 [ ] 会解析失败";
            return out;
        }

        for (String k : root.keySet()) {
            sr.topLevelKeys.add(k);
        }

        // ---------- 基础字段（别名覆盖官方插件的键名） ----------
        facts.title = firstString(sr, root, "title",
                "title", "productName", "itemName", "goodsName", "subject", "name", "productTitle");
        facts.sourceUrl = firstString(sr, root, "sourceUrl",
                "sourceUrl", "url", "detailUrl", "link", "sourceLink");
        facts.sourceType = firstString(sr, root, "sourceType", "source", "sourceType");
        facts.sourceCategory = firstString(sr, root, "sourceCategory",
                "sourceCategory", "categoryName", "category", "categoryPath");
        // 插件导出的 sourceCategory 是对象 {"categoryId":"","categoryName":"..."}，
        // 上面的别名只认字符串；这里补对象形态，并显式消费避免被记为未识别键
        if (facts.sourceCategory == null) {
            JsonElement catEl = root.get("sourceCategory");
            if (catEl != null && catEl.isJsonObject()) {
                JsonObject co = catEl.getAsJsonObject();
                String cname = firstString(co, "categoryName", "name", "category");
                String cid = firstString(co, "categoryId", "id");
                if (cname != null) {
                    facts.sourceCategory = cname;
                } else if (cid != null) {
                    facts.sourceCategory = cid;
                }
                sr.consume("sourceCategory");
            }
        }

        // ---------- 价格：插件是 priceMinCny + priceMaxCny 两个键 ----------
        String pMin = firstString(sr, root, "priceMin", "priceMinCny", "minPrice", "priceStart");
        String pMax = firstString(sr, root, "priceMax", "priceMaxCny", "maxPrice", "priceEnd");
        if (pMin != null && !pMin.trim().isEmpty()) {
            facts.priceRange = (pMax != null && !pMax.trim().isEmpty() && !pMax.trim().equals(pMin.trim()))
                    ? pMin.trim() + "-" + pMax.trim() + " 元"
                    : pMin.trim() + " 元";
            facts.putAttribute("价格区间", facts.priceRange);
        } else {
            facts.priceRange = firstString(sr, root, "priceRange", "priceRange", "price", "priceInfo");
            if (facts.priceRange != null) {
                facts.putAttribute("价格区间", facts.priceRange);
            }
        }

        // ---------- 属性：attributes / attrs / props ----------
        JsonElement attrs = root.get("attributes");
        String attrKey = "attributes";
        if (attrs == null) { attrs = root.get("attrs"); attrKey = "attrs"; }
        if (attrs == null) { attrs = root.get("props"); attrKey = "props"; }
        if (attrs == null) { attrs = root.get("productProps"); attrKey = "productProps"; }
        if (attrs != null) {
            if (attrs.isJsonObject()) {
                sr.consume(attrKey);
                for (Map.Entry<String, JsonElement> e : attrs.getAsJsonObject().entrySet()) {
                    put(facts, sr, e.getKey(), asString(e.getValue()), attrKey);
                }
            } else if (attrs.isJsonArray()) {
                sr.consume(attrKey);
                for (JsonElement el : attrs.getAsJsonArray()) {
                    if (!el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    String name = firstString(o, "name", "key", "attrName", "propName");
                    String value = firstString(o, "value", "attrValue", "text", "propValue");
                    put(facts, sr, name, value, attrKey);
                }
            }
        }

        // ---------- description：插件把全部属性塞在一段多行文本里 ----------
        JsonElement desc = root.get("description");
        if (desc == null) desc = root.get("desc");
        if (desc == null) desc = root.get("detail");
        if (desc != null && desc.isJsonPrimitive()) {
            sr.consume(root.has("description") ? "description" : (root.has("desc") ? "desc" : "detail"));
            parseDescription(facts, sr, desc.getAsString());
        }

        // ---------- 图片：主图 + 详情图 ----------
        collectImages(facts, sr, root, "images", "imageUrls", "picUrls");
        collectImages(facts, sr, root, "detailImages", "detailImageList", "descImages");

        // ---------- SKU：补属性、补尺寸、补价格 ----------
        JsonElement sku = root.get("skuList");
        String skuKey = "skuList";
        if (sku == null) { sku = root.get("skus"); skuKey = "skus"; }
        if (sku != null) {
            sr.consume(skuKey);
            parseSkuList(facts, sr, sku);
        }
        sr.consume("selectedSku");

        // ---------- 包装/元数据键：显式消费，避免污染「未识别」 ----------
        consumePackaging(facts, sr, root, "packageDimensions", "packageSize");
        consumeSilently(sr, root, "offerId", "sourcePlatform", "collectedAt", "rawEvidence",
                "weight_g", "weightKg", "shopName", "sellerName", "salesCount", "stockTotal");

        // ---------- 缺失项 / 来源说明 ----------
        JsonElement missing = root.get("missing");
        if (missing != null && missing.isJsonArray()) {
            sr.consume("missing");
            for (JsonElement el : missing.getAsJsonArray()) {
                if (el.isJsonPrimitive()) {
                    facts.missingFacts.add(el.getAsString());
                }
            }
        }
        String note = firstString(root, "sourceNote", "note");
        if (note != null) {
            sr.consume(root.has("sourceNote") ? "sourceNote" : "note");
            facts.addSource("来源说明", note);
        }

        // ---------- 派生旧字段（只补空，兼容旧代码） ----------
        facts.deriveTypedViews();

        // ---------- 收尾校验 ----------
        if (facts.dimensions.allUnknown()) {
            if (!facts.missingFacts.contains("productSize")) {
                facts.missingFacts.add("productSize");
            }
            facts.missingFacts.add("本体尺寸未提供：尺寸图不得标注具体数值，只能标「Размеры уточняются」");
        }
        if (facts.imageUrls.isEmpty()) {
            facts.missingFacts.add("未取得商品图片 URL：可用官方插件导出后重试");
        }
        if (facts.title == null || facts.title.trim().isEmpty()) {
            facts.title = "（未取得标题）";
            facts.missingFacts.add("商品标题缺失");
        }

        finishReport(sr, facts);
        return out;
    }

    // ======================= 属性解析 =======================

    private void put(ProductFacts f, CollectSchemaReport sr, String key, String value, String source) {
        if (key == null || value == null || value.trim().isEmpty()) return;
        f.putAttribute(decodeEntities(key.trim()), decodeEntities(value.trim()));
        sr.field("attributes." + key.trim(), source);
    }

    /** 插件描述里常见 &gt; 之类的实体（如「朱砂橙&gt;350ml」），解析时还原成字符 */
    private static String decodeEntities(String s) {
        if (s == null || s.indexOf('&') < 0) return s;
        return s.replace("&gt;", ">").replace("&lt;", "<").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&nbsp;", " ").replace("&amp;", "&");
    }

    /**
     * 解析多行「键: 值」。属性已有则跳过（attributes 结构化来源优先）。
     */
    private void parseDescription(ProductFacts f, CollectSchemaReport sr, String desc) {
        if (desc == null || desc.trim().isEmpty()) return;
        String[] lines = desc.split("\\r?\\n");
        int read = 0;
        int used = 0;
        for (String raw : lines) {
            if (read++ >= MAX_DESC_LINES) {
                f.markMissing("description 过长", "仅解析前 " + MAX_DESC_LINES + " 行");
                break;
            }
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("http")) continue;
            Matcher m = KV.matcher(line);
            if (!m.matches()) continue;              // 无冒号：自由文案，不当属性
            String k = m.group(1).trim();
            String v = m.group(2).trim();
            if (k.isEmpty() || v.isEmpty()) continue;
            if (f.attributes.containsKey(k)) continue;
            f.putAttribute(decodeEntities(k), decodeEntities(v));
            sr.field("attributes." + k, "description");
            if (++used >= MAX_ATTRS) {
                f.markMissing("属性过多", "已截断至 " + MAX_ATTRS + " 条");
                break;
            }
        }
    }

    // ======================= 图片 =======================

    private void collectImages(ProductFacts f, CollectSchemaReport sr, JsonObject root, String... keys) {
        for (String key : keys) {
            JsonElement el = root.get(key);
            if (el == null || !el.isJsonArray()) continue;
            sr.consume(key);
            int before = f.imageUrls.size();
            for (JsonElement it : el.getAsJsonArray()) {
                if (f.imageUrls.size() >= MAX_IMAGES) break;
                String u = null;
                if (it.isJsonPrimitive()) {
                    u = it.getAsString();
                } else if (it.isJsonObject()) {
                    u = firstString(it.getAsJsonObject(), "url", "src", "imageUrl", "imgUrl");
                }
                if (u != null && u.startsWith("http") && !f.imageUrls.contains(u)) {
                    f.imageUrls.add(u);
                }
            }
            int added = f.imageUrls.size() - before;
            if (added > 0) {
                sr.field("imageUrls(+" + added + ")", key);
            }
        }
    }

    // ======================= SKU =======================

    /**
     * SKU 兜底：把各 SKU 的键值并集补进属性；单值键直接入属性，多值键合并为「可选…」；
     * 含尺寸信号的值尝试解析成本体尺寸（仅数值型，包装尺寸仍排除）。
     */
    private void parseSkuList(ProductFacts f, CollectSchemaReport sr, JsonElement sku) {
        if (sku == null || !sku.isJsonArray()) return;
        JsonArray arr = sku.getAsJsonArray();
        if (arr.size() == 0) return;

        Map<String, Set<String>> union = new LinkedHashMap<String, Set<String>>();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                String k = e.getKey();
                if (k == null) continue;
                if (k.startsWith("_")) continue;                       // _dimensions 等内部字段
                if (k.matches("(?i).*(id|price|stock|image|pic|url|quantity|specDesc).*")) continue;
                // SKU 的 name 是「规格名」（如 4L 双耳），统一改名为可读键
                String label = "name".equalsIgnoreCase(k) || "skuName".equalsIgnoreCase(k) ? "规格" : k;
                String v = asString(e.getValue());
                if (v == null || v.trim().isEmpty()) continue;
                Set<String> set = union.get(label);
                if (set == null) {
                    set = new LinkedHashSet<String>();
                    union.put(label, set);
                }
                set.add(v.trim());
            }
        }

        for (Map.Entry<String, Set<String>> e : union.entrySet()) {
            String k = e.getKey();
            Set<String> vals = e.getValue();
            if (vals.isEmpty() || vals.size() > 8) continue;
            if (vals.size() == 1) {
                String v = vals.iterator().next();
                if (!f.attributes.containsKey(k)) {
                    f.putAttribute(k, v);
                    sr.field("attributes." + k, "skuList");
                }
            } else if (!f.attributes.containsKey(k)) {
                StringBuilder sb = new StringBuilder();
                for (String v : vals) {
                    if (sb.length() > 0) sb.append("、");
                    sb.append(v);
                }
                f.putAttribute("可选" + k, sb.toString());
                sr.field("attributes.可选" + k, "skuList");
            }
        }
    }

    // ======================= 键消费 =======================

    /** 包装尺寸/重量：记录来源但不进本体尺寸 */
    private void consumePackaging(ProductFacts f, CollectSchemaReport sr, JsonObject root, String... keys) {
        for (String key : keys) {
            JsonElement el = root.get(key);
            if (el == null) continue;
            sr.consume(key);
            String v = el.isJsonPrimitive() ? el.getAsString() : el.toString();
            if (v != null && !v.trim().isEmpty()) {
                f.addSource(key, v + "（包装尺寸，不作为本体尺寸依据）");
            }
        }
    }

    private void consumeSilently(CollectSchemaReport sr, JsonObject root, String... keys) {
        for (String key : keys) {
            if (root.has(key)) sr.consume(key);
        }
    }

    // ======================= 报告 =======================

    private void finishReport(CollectSchemaReport sr, ProductFacts f) {
        for (String k : sr.topLevelKeys) {
            if (!sr.consumed.contains(k)) {
                sr.unrecognized.add(k);
            }
        }
        if (f.attributes.isEmpty()) {
            sr.emptyFacts.add("attributes");
        }
        addIfEmpty(sr, "title", f.title);
        addIfEmpty(sr, "priceRange", f.priceRange);
        if (f.dimensions != null && f.dimensions.allUnknown()) {
            sr.emptyFacts.add("dimensions");
        }

        int total = sr.topLevelKeys.size();
        if (total > 0 && sr.unrecognized.isEmpty()) {
            sr.hint = "ok";
        } else if (total > 0 && sr.consumed.size() * 2 >= total) {
            sr.hint = "partial: 未识别键 " + sr.unrecognized;
        } else if (total > 0) {
            sr.hint = "looks_unmatched: 大部分顶层键未被识别，请核对导出格式；已识别 " + sr.consumed
                    + "，未识别 " + sr.unrecognized;
        }
    }

    private static void addIfEmpty(CollectSchemaReport sr, String name, String v) {
        if (v == null || v.trim().isEmpty() || ProductFacts.UNKNOWN.equalsIgnoreCase(v.trim())) {
            sr.emptyFacts.add(name);
        }
    }

    private String firstString(JsonObject o, String... keys) {
        for (String k : keys) {
            JsonElement el = o.get(k);
            if (el != null && el.isJsonPrimitive()) {
                String s = el.getAsString();
                if (s != null && !s.trim().isEmpty()) return s.trim();
            }
        }
        return null;
    }

    /** 记录命中的别名，供日志展示 title<-productName 这样的映射链 */
    private String firstString(CollectSchemaReport sr, JsonObject o, String target, String... keys) {
        for (String k : keys) {
            JsonElement el = o.get(k);
            if (el != null && el.isJsonPrimitive()) {
                String s = el.getAsString();
                if (s != null && !s.trim().isEmpty()) {
                    sr.field(target, k);
                    return s.trim();
                }
            }
        }
        return null;
    }

    private String asString(JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonPrimitive()) return el.getAsString();
        return el.toString();
    }
}
