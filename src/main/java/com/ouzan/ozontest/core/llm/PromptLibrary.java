package com.ouzan.ozontest.core.llm;

import com.ouzan.ozontest.core.model.ImageShotPlan;
import com.ouzan.ozontest.core.model.ProductFacts;

/**
 * 提示词库：所有 system prompt 与生图 prompt 集中管理，便于复盘讲解与现场微调。
 */
public final class PromptLibrary {

    private PromptLibrary() {
    }

    /** 通用铁律，四个任务共用 */
    private static final String IRON_RULES =
            "【铁律，最高优先级】\n"
                    + "1. 只能使用 <FACTS> 中出现的事实，一个字都不许扩写、推断或想象。\n"
                    + "2. 输入中为 UNKNOWN 的字段，输出必须写 \"UNKNOWN\"，并加入 missingFacts。\n"
                    + "3. 严禁编造尺寸、材质、认证、产地、起订量、销量、评价、功能或配件。\n"
                    + "4. 严禁使用绝对化表述：самый, лучший, №1, 100%, гарантированно, идеальный。\n"
                    + "5. 与事实冲突时，以 <FACTS> 为准，并把冲突写进 cautions。\n"
                    + "6. <WEAK_ATTRIBUTES> 中的条目是「卖家未提供有效值」，严禁写成卖点、特性或图片元素。\n"
                    + "7. 商品品类只能从 title 与 attributes 推断，禁止使用 FACTS 中未出现的品类词。\n";

    private static final String OUTPUT_RULE =
            "【输出契约】\n"
                    + "只输出一个 JSON 对象。不要 Markdown 代码围栏，不要任何解释、前言或后记。\n";

    // ---------- 1. 商品理解 ----------

    public static String understandSystem() {
        return "你是俄罗斯 Ozon 平台的资深电商选品与商品分析专家，擅长把中文 1688 商品信息转成准确的商品事实与卖点。\n"
                + IRON_RULES
                + OUTPUT_RULE
                + "输出 JSON 结构（字段名必须完全一致）：\n"
                + "{\n"
                + "  \"sellingPoints\": [\n"
                + "    {\"id\":\"SP1\",\"pointZh\":\"中文卖点\",\"pointRu\":\"俄语卖点\",\"evidence\":\"来源依据，引用 FACTS 中的字段\",\"confidence\":\"high|medium|low\"}\n"
                + "  ],\n"
                + "  \"targetAudience\": \"目标人群（中文）\",\n"
                + "  \"useScenarios\": [\"使用场景（中文）\"],\n"
                + "  \"cautions\": [\"需要注意/不得宣称的点\"],\n"
                + "  \"missingFacts\": [\"缺失字段名\"]\n"
                + "}\n"
                + "要求：sellingPoints 数量 4-6 条，每条必须能在 FACTS 找到对应字段作为 evidence；\n"
                + "若 dimensions 全部为 UNKNOWN，cautions 必须包含\"本体尺寸未提供，尺寸图不得标注数值\"。\n"
                + "俄语卖点必须是自然、语法正确的俄语；数值与单位的书写遵循 FACTS 中的原始值，不得换算或改写单位。\n"
                + "【自检】输出前逐个核对：每个数字是否都能在 FACTS 找到？找不到就改成 UNKNOWN。";
    }

    public static String understandUser(ProductFacts facts) {
        return facts.toFactsBlock()
                + "\n任务：基于以上事实，输出商品理解 JSON。不得引入 FACTS 之外的信息。\n";
    }

    // ---------- 2. 俄语文案 ----------

    public static String copySystem() {
        return "你是俄罗斯 Ozon 平台资深俄语文案专家，为电商主图与详情页撰写地道俄语文案。\n"
                + IRON_RULES
                + OUTPUT_RULE
                + "输出 JSON 结构：\n"
                + "{\n"
                + "  \"title\": \"俄语标题，不超过 200 字符\",\n"
                + "  \"bullets\": [\"5 条俄语卖点，每条不超过 80 字符\"],\n"
                + "  \"keywords\": [\"10 个俄语搜索关键词\"],\n"
                + "  \"description\": \"俄语商品描述，120-200 词\",\n"
                + "  \"sizeLine\": \"尺寸说明\"\n"
                + "}\n"
                + "硬性要求：bullets 必须正好 5 条；\n"
                + "全文只允许俄语（西里尔字母）：严禁出现汉字、日文假名与全角标点；FACTS 中的中文品牌名、货号、产地等，一律省略不译，禁止音译、禁止原样保留（如「走走看」「730皮革」绝不能出现在任何字段里）；\n"
                + "若本体尺寸为 UNKNOWN，sizeLine 必须严格等于 \"Размеры уточняются\"，且 description 中不得出现任何具体尺寸数字；\n"
                + "不得出现绝对化词；俄语用词要符合 Ozon 类目习惯；品类名词只能从 title 与 attributes 推断，禁止使用 FACTS 未出现的品类词。";
    }

    public static String copyUser(ProductFacts facts, String sellingPointsJson) {
        return facts.toFactsBlock()
                + "\n<CONFIRMED_SELLING_POINTS>\n" + sellingPointsJson + "\n</CONFIRMED_SELLING_POINTS>\n"
                + "\n任务：输出俄语文案 JSON。\n";
    }

    // ---------- 3. 套图规划 ----------

    public static String planSystem() {
        return "你是俄罗斯 Ozon 平台资深电商视觉策划，负责规划一整套商品图片的内容分工。\n"
                + IRON_RULES
                + OUTPUT_RULE
                + "输出 JSON 结构（shots 必须正好 6 张，type 顺序固定为 main, detail, selling_point, function, size, scene）：\n"
                + "{\n"
                + "  \"globalStyle\": \"整套图的统一风格（英文，用于生图 prompt）\",\n"
                + "  \"shots\": [\n"
                + "    {\"shotId\":\"01\",\"type\":\"main\",\"goalZh\":\"表达目标\",\"ruHeadline\":\"图上俄语主标题\",\n"
                + "     \"ruSubline\":\"图上俄语副标题（可空）\",\"visualDirection\":\"画面构图说明（英文）\",\n"
                + "     \"background\":\"背景说明（英文）\",\"props\":[\"道具（英文）\"],\n"
                + "     \"needReferenceImage\":true,\"textOnImage\":true,\"mustNotDo\":[\"禁止项\"]}\n"
                + "  ]\n"
                + "}\n"
                + "各张分工：main=完整主体+1~2 个核心卖点；detail=局部工艺/材质纹理；selling_point=核心优势可视化；\n"
                + "function=真实使用方式；size=尺寸标注；scene=真实使用场景。\n"
                + "硬性要求：\n"
                + "1) 第 5 张（size）的 ruHeadline 必须严格等于 \"Размеры уточняются\"，ruSubline 为空；\n"
                + "2) 俄语标题不得出现任何具体尺寸数字；\n"
                + "3) 不得设计任何 FACTS 中不存在的功能、配件或效果；\n"
                + "4) 各张图内容不得重复。";
    }

    public static String planUser(ProductFacts facts, String sellingPointsJson) {
        return facts.toFactsBlock()
                + "\n<CONFIRMED_SELLING_POINTS>\n" + sellingPointsJson + "\n</CONFIRMED_SELLING_POINTS>\n"
                + "\n任务：输出 6 张套图规划 JSON。\n";
    }

    // ---------- 4. 自检 ----------

    public static String checkSystem() {
        return "你是电商图片质量审核专家，负责对生成结果做事实一致性与视觉质量自检。\n"
                + IRON_RULES
                + OUTPUT_RULE
                + "输出 JSON 结构：\n"
                + "{\n"
                + "  \"issues\": [\"发现的问题\"],\n"
                + "  \"fixes\": [\"采取的修正措施\"],\n"
                + "  \"ozonComparison\": [\"与 Ozon 参考套图的差距\"],\n"
                + "  \"limitations\": [\"仍未解决的局限\"]\n"
                + "}\n"
                + "必须包含这条局限：本体尺寸未提供，尺寸图仅标注「Размеры уточняются」，未给出具体数值。";
    }

    public static String checkUser(ProductFacts facts, String reportSummary) {
        return facts.toFactsBlock()
                + "\n<GENERATION_REPORT>\n" + reportSummary + "\n</GENERATION_REPORT>\n"
                + "\n任务：输出自检 JSON。\n";
    }

    // ---------- 生图 prompt ----------

    /**
     * 把一张图的规划组装成生图 prompt。
     * 结构固定四段：场景构图 → 商品主体（只允许 facts）→ 图上俄语原文 → 约束禁止项。
     */
    public static String buildImagePrompt(ImageShotPlan.Shot shot, ProductFacts facts,
                                          ImageShotPlan plan, boolean withReference) {
        StringBuilder sb = new StringBuilder();
        sb.append("Professional e-commerce product photo for Ozon marketplace. ");

        // 场景与构图
        sb.append("Shot type: ").append(shotTypeEn(shot.type)).append(". ");
        if (shot.visualDirection != null && !shot.visualDirection.isEmpty()) {
            sb.append(shot.visualDirection).append(" ");
        }
        if (shot.background != null && !shot.background.isEmpty()) {
            sb.append("Background: ").append(shot.background).append(". ");
        } else if (plan != null && plan.globalStyle != null) {
            sb.append("Background: ").append(plan.globalStyle).append(". ");
        }

        // 商品主体：只允许 facts 中的内容，且不再假定是保温杯
        sb.append("Subject: ");
        if (withReference) {
            sb.append("the exact same product shown in the reference image, keep its shape, color, ");
            sb.append("material, texture and proportions unchanged; do not add or remove parts. ");
        } else if (facts != null && !facts.strongAttributes().isEmpty()) {
            sb.append("the product described only by these verified attributes: ");
        } else {
            sb.append("the product shown in the reference image, unchanged. ");
        }
        if (facts != null) {
            appendAttributeFacts(sb, facts, 8, shot.isSizeShot());
        }

        // 图上俄语：给出原文并加引号，避免模型自行编造文字
        if (shot.textOnImage && shot.ruHeadline != null && !shot.ruHeadline.isEmpty()) {
            sb.append("Text on image (Cyrillic, exact spelling, no typos): \"").append(shot.ruHeadline).append("\"");
            if (shot.ruSubline != null && !shot.ruSubline.isEmpty()) {
                sb.append(" and subline \"").append(shot.ruSubline).append("\"");
            }
            sb.append(". Render text sharp, correctly spelled, not cropped, high contrast. ");
        } else {
            sb.append("No text on image. ");
        }

        // 尺寸图专项硬约束：不许出现任何数值
        if (shot.isSizeShot()) {
            sb.append("Do not render any numeric dimension values or numbers. ");
            sb.append("Draw only dashed measurement guide lines with empty labels. ");
            sb.append("The only text allowed is \"Размеры уточняются\". ");
            sb.append("Even if partial measurements are known, do not print them. ");
        }

        // 通用禁止项
        sb.append("Do not invent specifications, accessories, certificates, badges or watermarks. ");
        sb.append("Do not add people. Do not add discount labels. ");
        sb.append("Do not render any Chinese characters; only the quoted Cyrillic text may appear. ");
        sb.append("Clean studio lighting, soft shadow, sharp focus, high resolution, consistent style. ");
        return sb.toString().replace("..", ".");
    }

    private static void appendIfPresent(StringBuilder sb, String label, String value) {
        if (value != null && !value.trim().isEmpty() && !"UNKNOWN".equalsIgnoreCase(value.trim())) {
            String en = translate(value);
            if (en != null && !en.isEmpty()) {
                sb.append(label).append(": ").append(en).append(". ");
            }
        }
    }

    /**
     * 把强证据属性写进 prompt：最多 max 条，值必须能英文化，否则整条丢弃。
     * 尺寸图额外跳过尺寸类属性——图上本来就不许出现数值。
     */
    private static void appendAttributeFacts(StringBuilder sb, ProductFacts f, int max, boolean skipDimensionKeys) {
        int used = 0;
        for (java.util.Map.Entry<String, String> e : f.strongAttributes().entrySet()) {
            if (used >= max) break;
            String key = e.getKey();
            String raw = e.getValue() == null ? "" : e.getValue();
            // 价格与货号类永不进图：平台禁止图上标价，货号对买家也无所指
            if (key.contains("价格") || key.contains("货号")) continue;
            if (skipDimensionKeys) {
                if (isDimensionKey(key)) continue;
                // 尺寸图红线：只要值里带数字就跳过（容量 5L、60 元这类都会与「不得出现数值」冲突）
                if (raw.matches(".*\\d.*")) continue;
            }
            String valEn = translate(raw);
            if (valEn == null || valEn.isEmpty() || containsCjk(valEn)) continue;   // 宁可不写，也不让中文进图
            String keyEn = translateKey(key);
            if (keyEn.isEmpty()) {
                sb.append(valEn).append(". ");
            } else {
                sb.append(keyEn).append(": ").append(valEn).append(". ");
            }
            used++;
        }
        if (used == 0) {
            sb.append("visual form strictly per the reference image. ");
        }
    }

    private static boolean isDimensionKey(String k) {
        return k.contains("尺寸") || k.contains("高度") || k.contains("直径")
                || k.contains("长度") || k.contains("宽度") || k.contains("重量");
    }

    /** 属性名英文化：精确表 -> 关键词表 -> 空（空则只输出值，不输出中文键） */
    static String translateKey(String k) {
        if (k == null) return "";
        String v = ATTR_KEY_EN.get(k);
        if (v != null) return v;
        for (String[] kv : ATTR_KEY_KEYWORDS) {
            if (k.contains(kv[0])) return kv[1];
        }
        return "";
    }

    /** 监控生图 prompt 的属性映射覆盖率，写入日志便于持续补表 */
    public static String attributeCoverage(ProductFacts f) {
        int total = 0;
        int ok = 0;
        StringBuilder missed = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : f.strongAttributes().entrySet()) {
            total++;
            String en = translate(e.getValue());
            if (en != null && !en.isEmpty() && !containsCjk(en)) {
                ok++;
            } else {
                if (missed.length() > 0) missed.append(",");
                missed.append(e.getKey());
            }
        }
        return ok + "/" + total + (missed.length() > 0 ? " 未映射=" + missed : "");
    }

    /**
     * 把中文属性值转成英文描述，避免中文被画到图上。
     * 先做整值映射，再做关键词替换，仍有中文则剔除该属性（宁可不写，也不让模型画中文）。
     */
    static String translate(String zh) {
        if (zh == null) return "";
        String s = zh.trim();
        if (!containsCjk(s)) return s;

        String mapped = EN_VALUES.get(s);
        if (mapped != null) return mapped;

        String r = s;
        for (String[] kv : EN_KEYWORDS) {
            r = r.replace(kv[0], kv[1]);
        }
        // 去掉剩余中文与中文标点
        r = r.replaceAll("[\\u4e00-\\u9fa5]+", " ").replaceAll("，", ", ").replaceAll("[、；]", ", ");
        r = r.replaceAll("\\s+", " ").trim();
        r = r.replaceAll("^[,;\\s]+", "").replaceAll("[,;\\s]+$", "");
        return r;
    }

    private static boolean containsCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FA5) return true;
        }
        return false;
    }

    private static final java.util.Map<String, String> EN_VALUES = new java.util.HashMap<String, String>();

    /** 属性名精确映射：命中则输出 "Key: value"，未命中退化为只输出 value */
    private static final java.util.Map<String, String> ATTR_KEY_EN = new java.util.HashMap<String, String>();

    /** 属性名模糊映射（按 contains 命中的通用词根） */
    private static final String[][] ATTR_KEY_KEYWORDS = {
            {"容量", "Capacity"},
            {"规格", "Size"},
            {"锅体材质", "Body material"},
            {"锅底材质", "Base material"},
            {"内胆", "Inner material"},
            {"外壳", "Outer material"},
            {"材质", "Material"},
            {"功能", "Function"},
            {"特色", "Feature"},
            {"风格", "Style"},
            {"适用炉灶", "Compatible cooktops"},
            {"适用", "Suitable for"},
            {"颜色", "Color"},
            {"产地", "Origin"},
            {"工艺", "Craft"},
            {"定制", "Customization"},
            {"重量", "Weight"},
            {"尺寸", "Size"},
            {"深度", "Depth"},
            {"直径", "Diameter"},
            {"高度", "Height"},
            {"保温", "Insulation"}
    };

    private static final String[][] EN_KEYWORDS = {
            {"双层真空", "double-wall vacuum insulation"},
            {"真空", "vacuum insulation"},
            {"食品级", "food-grade"},
            {"不锈钢", "stainless steel"},
            {"内胆", "inner liner"},
            {"外壳", "outer shell"},
            {"旋盖式", "screw lid"},
            {"旋盖", "screw lid"},
            {"无茶隔", "no tea strainer"},
            {"硅胶", "silicone"},
            {"一体化", "integrated"},
            {"提绳", "loop handle"},
            {"提手", "handle"},
            {"杯盖", "lid"},
            {"颜色", "colors"},
            {"色系", "color options"},
            {"种", " types"},
            {"保温", "keeps warm "},
            {"小时", " hours"},
            {"容量", "capacity"},
            {"起批", "MOQ"},
            {"起订", "MOQ"},
            {"个", " pcs"},
            {"丝印", "silk screen"},
            {"激光雕刻", "laser engraving"},
            {"热转印", "heat transfer"},
            {"定制", "customization"},
            {"产地", "origin"},
            {"浙江永康", "Yongkang, Zhejiang"},
            // 锅具/家居类
            {"复合多层底", "multi-layer composite base"},
            {"多层复合", "multi-layer composite base"},
            {"三层复合", "triple-layer composite base"},
            {"复底", "composite base"},
            {"一体成型", "one-piece construction"},
            {"不易生锈", "rust-resistant"},
            {"不易粘", "non-stick"},
            {"不粘", "non-stick"},
            {"电磁炉", "induction cooktop"},
            {"燃气灶", "gas stove"},
            {"明火", "open flame"},
            {"通用", "universal"},
            {"多功能", "multi-purpose"},
            {"中式", "Chinese style"},
            {"木柄", "wooden handle"},
            {"双耳", "double handles"},
            {"加厚", "thickened"},
            {"铝合金", "aluminum alloy"},
            {"铸铁", "cast iron"},
            {"玻璃", "glass"},
            {"陶瓷", "ceramic"},
            {"纸盒", "carton box"},
            {"以上", " and above"},
            {"以下", " and below"},
            {"锅盖", "lid"},
            {"锅", "pot"},
            {"炉", "cooktop"}
    };

    static {
        EN_VALUES.put("旋盖式，无茶隔", "screw lid without tea strainer");
        EN_VALUES.put("双层真空", "double-wall vacuum insulation");
        EN_VALUES.put("一体化硅胶提绳", "integrated silicone loop handle");
        EN_VALUES.put("304 食品级不锈钢", "food-grade 304 stainless steel");
        EN_VALUES.put("201 不锈钢", "201 stainless steel");
        EN_VALUES.put("16 种颜色可选", "available in 16 colors");
        EN_VALUES.put("6-12 小时", "6-12 hours");
        EN_VALUES.put("2 个起批", "MOQ 2 pcs");
        EN_VALUES.put("浙江永康", "Yongkang, Zhejiang, China");
        EN_VALUES.put("丝印、激光雕刻、热转印", "silk screen, laser engraving, heat transfer");
        // 锅具
        EN_VALUES.put("201不锈钢", "201 stainless steel");
        EN_VALUES.put("复合多层底", "multi-layer composite base");
        EN_VALUES.put("多功能", "multi-purpose");
        EN_VALUES.put("通用", "universal");
        EN_VALUES.put("中式", "Chinese style");
        EN_VALUES.put("不易生锈", "rust-resistant");
        EN_VALUES.put("纸盒", "carton box");
        EN_VALUES.put("优等品", "premium grade");
        EN_VALUES.put("不粘", "non-stick");

        ATTR_KEY_EN.put("容量", "Capacity");
        ATTR_KEY_EN.put("锅体材质", "Body material");
        ATTR_KEY_EN.put("锅底材质", "Base material");
        ATTR_KEY_EN.put("内胆材质", "Inner material");
        ATTR_KEY_EN.put("外壳材质", "Outer material");
        ATTR_KEY_EN.put("功能", "Function");
        ATTR_KEY_EN.put("特色", "Feature");
        ATTR_KEY_EN.put("风格", "Style");
        ATTR_KEY_EN.put("适用炉灶", "Compatible cooktops");
        ATTR_KEY_EN.put("颜色数量", "Colors");
        ATTR_KEY_EN.put("产地", "Origin");
        ATTR_KEY_EN.put("保温时长", "Insulation time");
        ATTR_KEY_EN.put("结构", "Construction");
        ATTR_KEY_EN.put("锅盖类型", "Lid type");
        ATTR_KEY_EN.put("深度", "Depth");
    }

    private static String shotTypeEn(String type) {
        if (type == null) return "product photo";
        switch (type) {
            case "main": return "clean hero shot, product centered, generous white space";
            case "detail": return "macro close-up detail shot";
            case "selling_point": return "benefit visualization with clear layout";
            case "function": return "in-use demonstration shot";
            case "size": return "dimension layout with measurement guides";
            case "scene": return "lifestyle scene shot";
            default: return "product photo";
        }
    }
}
