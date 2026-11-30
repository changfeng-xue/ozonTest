package com.ouzan.ozontest.core;

import com.ouzan.ozontest.core.model.ProductFacts;
import com.ouzan.ozontest.core.model.RussianCopy;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 俄语文本守卫：把混进俄语文案里的汉字与全角字符清干净。
 *
 * <p>背景：1688 商品原名里带中文品牌（如「走走看」）与货号（如「730皮革」），
 * LLM 会原样抄进俄语标题与描述。prompt 里虽然写了「不得出现中文」，但模型并不保证遵守，
 * 因此这里再做一层硬过滤——宁可少一句话，也不让中文进 Ozon 文案。</p>
 *
 * <p>策略：</p>
 * <ul>
 *   <li>标题 / 卖点 / 关键词：删掉汉字后归一化空格，删空则丢弃；</li>
 *   <li>描述：逐句处理。含汉字的「Артикул / Бренд」句整句丢弃（半截货号比没有更糟），
 *       其余句子删掉汉字后保留；删完没有西里尔字母、或只剩一两个词的残句直接丢弃；</li>
 *   <li>清洗后为空由 {@link CopyService} 用模板兜底，不返回空串。</li>
 * </ul>
 */
public final class RuTextGuard {

    private RuTextGuard() {
    }

    /** 汉字、假名、中文标点、全角字符 */
    private static boolean isCjk(char ch) {
        return (ch >= 0x4E00 && ch <= 0x9FFF)      // CJK 统一汉字
                || (ch >= 0x3400 && ch <= 0x4DBF)  // 扩展 A
                || (ch >= 0xF900 && ch <= 0xFAFF)  // 兼容汉字
                || (ch >= 0x3000 && ch <= 0x303F)  // 中文标点（、【】等）
                || (ch >= 0xFF00 && ch <= 0xFFEF); // 全角字符
    }

    public static boolean hasCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            if (isCjk(s.charAt(i))) return true;
        }
        return false;
    }

    private static boolean hasCyrillic(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= 0x0400 && ch <= 0x04FF) return true;
        }
        return false;
    }

    /**
     * 单行清洗：汉字与全角字符换成空格占位（避免把相邻两个词粘成一个），
     * 再收拾留下的空洞：连续空格、标点前空格、连用标点、冒号后接句号。
     */
    public static String strip(String s) {
        if (s == null) return null;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            sb.append(isCjk(ch) ? ' ' : ch);
        }
        return sb.toString()
                .replace('\u00A0', ' ')
                .replaceAll("\\s+", " ")
                .replaceAll("\\s+([,.;:!?])", "$1")        // 标点前的空格
                .replaceAll("([,;:])\\s*([,.;:!?])", "$1") // 连用标点，留前一个
                .replaceAll("([—–])\\s*\\.", "$1")         // 破折号后直接句号
                .replaceAll("\\s+", " ")
                .trim();
    }

    /** 货号 / 品牌类句子：去掉中文后只剩半截编号，整句丢弃比留着更好 */
    private static boolean isIdentitySentence(String s) {
        String low = s.toLowerCase();
        return low.contains("артикул") || low.contains("бренд") || low.contains("маркиров");
    }

    /** 描述清洗：按段落切分，段内逐句过滤，保留原有段落结构 */
    public static String stripParagraph(String s) {
        if (s == null) return null;
        if (!hasCjk(s)) return s.trim();
        List<String> paragraphs = new ArrayList<String>();
        for (String para : s.trim().split("\\n\\s*\\n")) {
            String clean = cleanSentences(para);
            if (!clean.isEmpty()) paragraphs.add(clean);
        }
        return String.join("\n\n", paragraphs).trim();
    }

    private static String cleanSentences(String para) {
        String[] parts = para.trim().split("(?<=[.!?])\\s+");
        List<String> kept = new ArrayList<String>();
        for (String part : parts) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            boolean dirty = hasCjk(p);
            String clean = strip(p);
            if (clean == null || clean.isEmpty()) continue;
            if (dirty) {
                if (!hasCyrillic(clean)) continue;
                if (isIdentitySentence(p)) continue;
                // 只剩「Модель」「Бренд」这类残句，留着的语义噪音大于信息
                if (clean.replaceAll("[^А-Яа-яЁё]", "").length() < 6) continue;
            }
            kept.add(clean);
        }
        return String.join(" ", kept).trim();
    }

    /**
     * 清洗整份文案（就地修改）。
     *
     * @return 实际被改动过的字段名，供日志留痕；无改动返回空列表
     */
    public static List<String> sanitize(RussianCopy c, ProductFacts facts) {
        List<String> touched = new ArrayList<String>();
        if (c == null) return touched;

        String title = strip(c.title);
        if (title != null && !title.equals(c.title)) {
            if (title.isEmpty()) {
                // 标题被清空：退回「品类词 + 属性短语」，绝不把中文交回去
                String cat = RuGlossary.category(facts.title, facts.sourceCategory);
                String top = RuGlossary.topAttributePhrase(facts);
                title = (cat + (top.isEmpty() ? "" : " " + top)).trim();
            }
            c.title = title;
            touched.add("title");
        }

        if (c.bullets != null) {
            List<String> kept = new ArrayList<String>();
            for (String b : c.bullets) {
                String clean = strip(b);
                if (clean == null || clean.isEmpty()) continue;
                if (!kept.contains(clean)) kept.add(clean);
            }
            if (!kept.equals(c.bullets)) {
                c.bullets = kept;
                touched.add("bullets");
            }
        }

        if (c.keywords != null) {
            LinkedHashSet<String> kept = new LinkedHashSet<String>();
            for (String k : c.keywords) {
                String clean = strip(k);
                if (clean == null || clean.isEmpty()) continue;
                kept.add(clean);
            }
            if (kept.size() != c.keywords.size()
                    || !new ArrayList<String>(kept).equals(c.keywords)) {
                c.keywords = new ArrayList<String>(kept);
                touched.add("keywords");
            }
        }

        String desc = stripParagraph(c.description);
        if (desc != null && !desc.equals(c.description)) {
            c.description = desc;
            touched.add("description");
        }

        String size = strip(c.sizeLine);
        if (size != null && !size.equals(c.sizeLine)) {
            c.sizeLine = size;
            touched.add("sizeLine");
        }
        return touched;
    }
}
