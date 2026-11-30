package com.ouzan.ozontest.core;

import com.ouzan.ozontest.core.model.ProductFacts;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 中→俄术语表（确定性映射，不做自由翻译）。
 *
 * 为什么不用翻译接口：模板兜底路径没有 LLM 可用，而「编造一个看起来像俄语的词」
 * 比留空更危险——会被直接画到商品图上。因此这里只做「命中才替换，未命中返回空」。
 *
 * 覆盖范围：品类词、常见材质、容量/尺寸单位、产地、风格。未覆盖的新品类，
 * 由调用方降级为通用表述（如「Характеристики уточняйте у продавца」）。
 */
public final class RuGlossary {

    private RuGlossary() {
    }

    /** 词条：中文片段 -> 俄语（按 contains 匹配，长词优先） */
    private static final Map<String, String> TERMS = new LinkedHashMap<String, String>();

    static {
        // ---- 品类 ----
        TERMS.put("保温杯", "Термокружка");
        TERMS.put("保温壶", "Термос");
        TERMS.put("焖烧杯", "Термос для еды");
        TERMS.put("汤锅", "Кастрюля");
        TERMS.put("奶锅", "Ковш");
        TERMS.put("火锅", "Кастрюля для горячего");
        TERMS.put("炒锅", "Сковорода вок");
        TERMS.put("煎锅", "Сковорода");
        TERMS.put("锅", "Кастрюля");
        TERMS.put("水杯", "Стакан");
        TERMS.put("马克杯", "Кружка");
        TERMS.put("杯", "Кружка");
        TERMS.put("餐具", "Посуда");
        TERMS.put("饭盒", "Контейнер для еды");
        TERMS.put("收纳盒", "Органайзер");
        TERMS.put("背包", "Рюкзак");
        TERMS.put("毛巾", "Полотенце");
        TERMS.put("雨伞", "Зонт");

        // ---- 材质 ----
        TERMS.put("304食品级不锈钢", "нержавеющая сталь 304 пищевого класса");
        TERMS.put("食品级不锈钢", "нержавеющая сталь пищевого класса");
        TERMS.put("不锈钢", "нержавеющая сталь");
        TERMS.put("201不锈钢", "нержавеющая сталь 201");
        TERMS.put("复合多层底", "многослойное композитное дно");
        TERMS.put("三层复合", "трёхслойное композитное дно");
        TERMS.put("铝合金", "алюминиевый сплав");
        TERMS.put("铸铁", "чугун");
        TERMS.put("玻璃", "стекло");
        TERMS.put("陶瓷", "керамика");
        TERMS.put("硅胶", "силикон");
        TERMS.put("塑料", "пластик");
        TERMS.put("竹木", "бамбук");
        TERMS.put("木质", "дерево");

        // ---- 属性值 ----
        TERMS.put("不易生锈", "устойчивость к коррозии");
        TERMS.put("多功能", "многофункциональность");
        TERMS.put("一体成型", "цельная конструкция");
        TERMS.put("双层真空", "двойная вакуумная изоляция");
        TERMS.put("真空", "вакуумная изоляция");
        TERMS.put("通用", "универсальность");
        TERMS.put("中式", "китайский стиль");
        TERMS.put("北欧", "скандинавский стиль");
        TERMS.put("日式", "японский стиль");

        // ---- 产地 ----
        TERMS.put("永康", "Юнкан");
        TERMS.put("义乌", "Иу");
        TERMS.put("广东", "Гуандун");
        TERMS.put("浙江", "Чжэцзян");
        TERMS.put("福建", "Фуцзянь");
        TERMS.put("中国", "Китай");
    }

    private static final Pattern NUM_UNIT = Pattern.compile(
            "^\\s*(\\d+(?:\\.\\d+)?)\\s*(ml|毫升|ml\\.|l|升|cm|厘米|mm|毫米|g|克|kg|千克|寸)?\\s*$",
            Pattern.CASE_INSENSITIVE);

    /** 值翻译：整值命中优先，其次包含匹配；都未命中返回 null（调用方决定降级） */
    public static String value(String zh) {
        if (zh == null) return null;
        String s = zh.trim();
        if (s.isEmpty()) return null;
        String direct = TERMS.get(s);
        if (direct != null) return direct;
        // 长词优先，避免「不锈钢」先于「304食品级不锈钢」命中
        String best = null;
        int bestLen = 0;
        for (Map.Entry<String, String> e : TERMS.entrySet()) {
            if (s.contains(e.getKey()) && e.getKey().length() > bestLen) {
                best = e.getValue();
                bestLen = e.getKey().length();
            }
        }
        return best;
    }

    /** 容量/尺寸值：350ml → 350 мл；5L以上 → от 5 л */
    public static String measure(String zh) {
        if (zh == null) return "";
        String s = zh.trim();
        boolean atLeast = s.contains("以上") || s.contains("起");
        Matcher m = NUM_UNIT.matcher(s.replace("以上", "").replace("以下", ""));
        if (!m.matches()) return "";
        String num = m.group(1);
        String unit = m.group(2) == null ? "" : m.group(2).toLowerCase();
        String ru;
        if (unit.startsWith("ml") || unit.contains("毫升")) ru = "мл";
        else if ("l".equals(unit) || unit.contains("升")) ru = "л";
        else if (unit.startsWith("cm") || unit.contains("厘米")) ru = "см";
        else if (unit.startsWith("mm") || unit.contains("毫米")) ru = "мм";
        else if ("g".equals(unit) || unit.contains("克")) ru = "г";
        else if (unit.contains("kg") || unit.contains("千克")) ru = "кг";
        else if (unit.isEmpty()) return "";
        else ru = "см";
        return (atLeast ? "от " : "") + num + " " + ru;
    }

    /** 品类词：从标题与类目推断，兜底通用表述 */
    public static String category(String title, String sourceCategory) {
        String t = (title == null ? "" : title) + " " + (sourceCategory == null ? "" : sourceCategory);
        String best = null;
        int bestLen = 0;
        for (Map.Entry<String, String> e : TERMS.entrySet()) {
            String k = e.getKey();
            if (!isCategoryKey(k)) continue;
            if (t.contains(k) && k.length() > bestLen) {
                best = e.getValue();
                bestLen = k.length();
            }
        }
        return best == null ? "Товар для дома" : best;
    }

    /** 品类键白名单：避免把「不锈钢」当成品类 */
    private static boolean isCategoryKey(String k) {
        return k.endsWith("杯") || k.endsWith("壶") || k.endsWith("锅") || k.endsWith("盒")
                || k.endsWith("器") || k.endsWith("包") || k.endsWith("巾") || k.endsWith("伞")
                || k.endsWith("具") || k.endsWith("架");
    }

    /** 从事实里取「首要属性」的俄语短语，取不到返回空串 */
    public static String topAttributePhrase(ProductFacts f) {
        Map<String, String> strong = f.strongAttributes();
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (Map.Entry<String, String> e : strong.entrySet()) {
            if (used >= 2) break;
            String part = phrase(e.getKey(), e.getValue());
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(part);
            used++;
        }
        return sb.toString();
    }

    /** 单条属性 -> 俄语短语（宁可空，不编造） */
    public static String phrase(String key, String value) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty()) return "";
        String mv = measure(v);
        if (!mv.isEmpty()) return mv;

        String tv = value(v);
        if (tv != null) return tv;

        if (key != null && key.contains("产地")) {
            String o = value(v);
            return o == null ? "" : "производство: " + o;
        }
        return "";
    }
}
