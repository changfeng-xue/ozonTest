package com.ouzan.ozontest.core.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 归一化商品事实。
 * 这是整条链路唯一的事实来源：LLM 只能引用这里的字段，缺失一律写 UNKNOWN，
 * 从而在结构上保证「不编造参数」。
 *
 * 通用性说明（重要）：
 *  - {@link #attributes} 是唯一事实源，键为采集到的原始属性名（中文原样），保插入顺序。
 *    任何品类的属性都能放进来，不要求与下面的 typed 字段对应。
 *  - 下面的 typed 字段（capacity / innerMaterial ...）是历史遗留的「派生视图」，
 *    仅用于兼容旧代码与旧示例 JSON；新代码请一律读 attributes。
 *  - 证据分级：值为「否/无/咨询客服」这类拒绝提供的回答时标记 WEAK，
 *    在卖点、文案、生图 prompt 中一律排除，避免「是否进口: 否」被当成卖点。
 */
public class ProductFacts {

    public static final String UNKNOWN = "UNKNOWN";

    /** 证据强度：可直接用于卖点 */
    public static final String Q_STRONG = "STRONG";
    /** 事实项但非卖点（货号/型号/上市时间/包装等） */
    public static final String Q_NEUTRAL = "NEUTRAL";
    /** 弱证据：不是「值」而是「拒绝提供」，禁止当卖点、禁止进图片 */
    public static final String Q_WEAK = "WEAK";

    // ======================= 通用属性容器（唯一事实源） =======================

    /** 键=原始属性名，值=原始值；LinkedHashMap 保采集顺序（展示顺序与优先级依据） */
    public Map<String, String> attributes = new LinkedHashMap<String, String>();

    /** 属性 -> 证据等级（STRONG / NEUTRAL / WEAK），与 attributes 同键 */
    public Map<String, String> attributeQuality = new LinkedHashMap<String, String>();

    /** 弱证据键清单，供渲染/自检直接引用，免各处重复判断 */
    public List<String> weakAttributes = new ArrayList<String>();

    /** 插件导出的类目原文，仅用于展示与归类判断，不参与卖点推断 */
    public String sourceCategory;

    // ======================= 派生视图（兼容旧代码，勿新增依赖） =======================

    public String title;
    public String priceRange;
    public String capacity;
    public String innerMaterial;
    public String outerMaterial;
    public String structure;
    public String lidType;
    public String strap;
    public String colorCount;
    public String keepWarmHours;
    public List<String> customization = new ArrayList<String>();
    public String moq;
    public String origin;
    public String service;

    /** 产品本体尺寸；拿不到就保持 UNKNOWN，禁止用包装尺寸或估算值填充 */
    public Dimensions dimensions = new Dimensions();

    public List<String> imageUrls = new ArrayList<String>();
    public String sourceUrl;
    /** 数据来源：sample / plugin / auto */
    public String sourceType = "sample";
    /** 缺失字段说明（会显示在页面与自检记录中） */
    public List<String> missingFacts = new ArrayList<String>();
    /** 字段 -> 来源依据，供复盘核对 */
    public List<Source> sources = new ArrayList<Source>();

    // ======================= 证据分级 =======================

    private static final Set<String> WEAK_EXACT = new HashSet<String>(Arrays.asList(
            "否", "无", "不", "不可以", "不支持", "不提供", "暂无", "待定", "面议",
            "不详", "未知", "其他", "其它", "-", "—", "/", "0", "none", "no", "n/a", "na"));

    private static final String[] WEAK_CONTAINS = {"咨询", "客服", "详询", "联系", "看情况", "以实物为准"};

    private static final String[] NEUTRAL_KEYS = {
            "货号", "型号", "上市时间", "贸易属性", "是否进口", "是否有专利", "是否电动",
            "加工定制", "包装", "价格段", "质检", "质量等级", "品牌", "重量_g", "重量(g)"
    };

    /** 弱证据判定：值本身表示「未提供/不适用」 */
    public static boolean isWeakValue(String v) {
        if (v == null) return true;
        String s = v.trim();
        if (s.isEmpty()) return true;
        if (WEAK_EXACT.contains(s.toLowerCase())) return true;
        for (String w : WEAK_CONTAINS) {
            if (s.contains(w)) return true;
        }
        return false;
    }

    /** 中性键判定：事实项，但不是卖点 */
    public static boolean isNeutralKey(String k) {
        if (k == null) return false;
        for (String n : NEUTRAL_KEYS) {
            if (k.contains(n)) return true;
        }
        return false;
    }

    /** 写入一条属性（唯一入口）：自动判级、过滤空值、拦截包装尺寸 */
    public void putAttribute(String key, String value) {
        if (key == null) return;
        String k = key.trim();
        if (k.isEmpty()) return;
        if (value == null) return;
        String v = value.trim();
        if (v.isEmpty()) return;

        // 包装尺寸永远不能当本体尺寸，但仍保留来源记录
        if (k.contains("包装") && (k.contains("尺寸") || k.contains("长") || k.contains("宽")
                || k.contains("高") || k.contains("重"))) {
            addSource(k, v + "（包装尺寸，不作为本体尺寸依据）");
            return;
        }

        if (attributes.containsKey(k)) return;   // 先到先得：attributes > description > props
        String q = isWeakValue(v) ? Q_WEAK : (isNeutralKey(k) ? Q_NEUTRAL : Q_STRONG);
        attributes.put(k, v);
        attributeQuality.put(k, q);
        if (Q_WEAK.equals(q) && !weakAttributes.contains(k)) {
            weakAttributes.add(k);
        }
    }

    /** 模糊取值：按关键字片段顺序找第一个非空、非弱证据的值 */
    public String attr(String... keyFragments) {
        if (keyFragments == null) return null;
        for (String frag : keyFragments) {
            if (frag == null) continue;
            for (Map.Entry<String, String> e : attributes.entrySet()) {
                if (e.getKey().contains(frag) && !Q_WEAK.equals(attributeQuality.get(e.getKey()))) {
                    return e.getValue();
                }
            }
        }
        return null;
    }

    /** 仅强证据属性（保插入顺序），用于卖点选择与生图 prompt */
    public Map<String, String> strongAttributes() {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> e : attributes.entrySet()) {
            if (Q_STRONG.equals(attributeQuality.get(e.getKey()))) {
                m.put(e.getKey(), e.getValue());
            }
        }
        return m;
    }

    /** 采集是否为空壳：无标题、无属性、无图片 */
    public boolean isEmpty() {
        boolean noTitle = title == null || title.trim().isEmpty()
                || "（未取得标题）".equals(title.trim()) || "（无法解析）".equals(title.trim());
        return attributes.isEmpty() && noTitle && imageUrls.isEmpty();
    }

    // ======================= 派生 =======================

    /** 由 attributes 补写旧字段（只补空、不覆盖，保证旧 JSON 与手工值兼容） */
    public void deriveTypedViews() {
        if (isBlank(capacity)) capacity = attr("容量", "规格", "净含量");
        if (isBlank(innerMaterial)) innerMaterial = attr("内胆", "内壁", "内衬");
        if (isBlank(outerMaterial)) outerMaterial = attr("外壳", "外壁", "外层", "锅体材质", "材质");
        if (isBlank(structure)) structure = attr("结构", "真空", "层数");
        if (isBlank(lidType)) lidType = attr("盖");
        if (isBlank(strap)) strap = attr("提绳", "提手", "挂绳", "把手", "手柄");
        if (isBlank(colorCount)) colorCount = attr("颜色", "色系");
        if (isBlank(keepWarmHours)) keepWarmHours = attr("保温", "时长");
        if (isBlank(moq)) moq = attr("起订", "起批", "起批量", "MOQ");
        if (isBlank(origin)) origin = attr("产地", "厂址", "生产地");
        if (isBlank(service)) service = attr("服务", "售后", "发货");
        if (customization.isEmpty()) {
            String cu = attr("定制", "工艺", "印刷");
            if (cu != null) {
                for (String part : cu.split("[、,，/]")) {
                    if (!part.trim().isEmpty() && !customization.contains(part.trim())) {
                        customization.add(part.trim());
                    }
                }
            }
        }
        deriveDimensions();
    }

    /** 从属性中提取本体尺寸：必须是纯数值型、非弱证据、非包装 */
    private void deriveDimensions() {
        for (Map.Entry<String, String> e : attributes.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (Q_WEAK.equals(attributeQuality.get(k))) continue;
            if (k.contains("包装")) continue;

            if (isBlank(dimensions.diameter) && k.contains("直径")) {
                if (looksLikeMeasure(v)) dimensions.diameter = v;
            } else if (isBlank(dimensions.height) && (k.contains("高度") || "高".equals(k))) {
                if (looksLikeMeasure(v)) dimensions.height = v;
            } else if (isBlank(dimensions.length) && (k.contains("长度") || "长".equals(k))) {
                if (looksLikeMeasure(v)) dimensions.length = v;
            } else if (isBlank(dimensions.width) && (k.contains("宽度") || "宽".equals(k))) {
                if (looksLikeMeasure(v)) dimensions.width = v;
            } else if (k.contains("尺寸") && !k.contains("包装")) {
                parseCompositeSize(v);
            }
        }
    }

    /** 形如 20*12cm / 20×12×8cm → 长/宽/高（仅数值型，否则忽略） */
    private void parseCompositeSize(String v) {
        if (v == null) return;
        String s = v.toLowerCase().replace("厘米", "cm").replace("毫米", "mm").replace("×", "*");
        String[] parts = s.split("\\*");
        if (parts.length < 2) return;
        String p0 = parts[0].replaceAll("[^0-9.]", "");
        String p1 = parts[1].replaceAll("[^0-9.]", "");
        if (p0.isEmpty() || p1.isEmpty()) return;
        try {
            Double.parseDouble(p0);
            Double.parseDouble(p1);
        } catch (NumberFormatException e) {
            return;
        }
        if (isBlank(dimensions.length)) dimensions.length = parts[0].trim();
        if (isBlank(dimensions.width)) dimensions.width = parts[1].trim();
        if (parts.length >= 3) {
            String p2 = parts[2].replaceAll("[^0-9.]", "");
            if (!p2.isEmpty() && isBlank(dimensions.height)) dimensions.height = parts[2].trim();
        }
    }

    /** 形如 20cm / 6.5 厘米 / 20-30cm 视为有效尺寸 */
    private static boolean looksLikeMeasure(String v) {
        if (v == null) return false;
        String s = v.trim().toLowerCase().replace("厘米", "cm").replace("毫米", "mm");
        return s.matches("^\\d+(\\.\\d+)?\\s*(-\\s*\\d+(\\.\\d+)?)?\\s*(cm|mm|m|in)?$");
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty() || UNKNOWN.equalsIgnoreCase(v.trim());
    }

    // ======================= 辅助结构 =======================

    public static class Dimensions {
        public String height = UNKNOWN;
        public String diameter = UNKNOWN;
        public String length = UNKNOWN;
        public String width = UNKNOWN;

        public boolean allUnknown() {
            return isUnknown(height) && isUnknown(diameter) && isUnknown(length) && isUnknown(width);
        }

        private static boolean isUnknown(String v) {
            return v == null || v.trim().isEmpty() || UNKNOWN.equalsIgnoreCase(v.trim());
        }

        /** 可读描述，用于页面与 prompt */
        public String describe() {
            if (allUnknown()) {
                return "本体尺寸待确认（1688 页面未提供，不得编造或用包装尺寸替代）";
            }
            StringBuilder sb = new StringBuilder();
            if (!isUnknown(height)) sb.append("高 ").append(height).append("；");
            if (!isUnknown(diameter)) sb.append("直径 ").append(diameter).append("；");
            if (!isUnknown(length)) sb.append("长 ").append(length).append("；");
            if (!isUnknown(width)) sb.append("宽 ").append(width).append("；");
            return sb.toString();
        }
    }

    public static class Source {
        public String field;
        public String evidence;

        public Source() {
        }

        public Source(String field, String evidence) {
            this.field = field;
            this.evidence = evidence;
        }
    }

    public void addSource(String field, String evidence) {
        if (field != null && evidence != null) {
            sources.add(new Source(field, evidence));
        }
    }

    public void markMissing(String field, String reason) {
        if (!missingFacts.contains(field)) {
            missingFacts.add(field);
        }
        if (reason != null) {
            missingFacts.add(reason);
        }
    }

    /**
     * 供 LLM 使用的事实块：全量属性（随品类自适应），弱证据单列禁止清单。
     * 有长度护栏，避免属性过多把 prompt 撑爆。
     */
    public String toFactsBlock() {
        StringBuilder sb = new StringBuilder();
        sb.append("<FACTS>\n");
        sb.append("title: ").append(nvl(title)).append("\n");
        sb.append("priceRange: ").append(nvl(priceRange)).append("\n");
        if (sourceCategory != null && !sourceCategory.trim().isEmpty()) {
            sb.append("category: ").append(sourceCategory.trim()).append("\n");
        }

        int limit = 60;
        int total = attributes.size();
        sb.append("attributes[").append(total).append("]:\n");
        if (total == 0) {
            sb.append("- (none: 采集未解析到任何属性)\n");
        } else {
            int n = 0;
            for (Map.Entry<String, String> e : attributes.entrySet()) {
                if (n >= limit) break;
                sb.append("- ").append(e.getKey()).append(": ").append(truncate(e.getValue(), 120)).append("\n");
                n++;
            }
            if (total > limit) {
                sb.append("- ...（另有 ").append(total - limit).append(" 条属性已省略）\n");
            }
        }

        sb.append("dimensions(height/diameter/length/width): ")
                .append(dimensions.height).append(" / ")
                .append(dimensions.diameter).append(" / ")
                .append(dimensions.length).append(" / ")
                .append(dimensions.width).append("\n");
        sb.append("images: ").append(imageUrls == null ? 0 : imageUrls.size()).append("\n");
        sb.append("</FACTS>\n");

        // 显式禁止清单：LLM 最容易把「是否进口: 否」当成卖点
        sb.append("<WEAK_ATTRIBUTES>");
        if (weakAttributes.isEmpty()) {
            sb.append("none");
        } else {
            StringBuilder w = new StringBuilder();
            for (String k : weakAttributes) {
                if (w.length() > 0) w.append("；");
                String v = attributes.get(k);
                w.append(k).append(": ").append(v == null ? "" : v);
            }
            sb.append(w);
        }
        sb.append("</WEAK_ATTRIBUTES>\n");

        sb.append("<MISSING_FACTS>")
                .append(missingFacts == null || missingFacts.isEmpty() ? "none" : String.join("; ", missingFacts))
                .append("</MISSING_FACTS>\n");
        return sb.toString();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String t = s.replace("\n", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private static String nvl(String v) {
        return (v == null || v.trim().isEmpty()) ? UNKNOWN : v;
    }
}
