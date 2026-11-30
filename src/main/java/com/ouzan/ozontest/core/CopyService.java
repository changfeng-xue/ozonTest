package com.ouzan.ozontest.core;

import com.ouzan.ozontest.core.llm.LlmService;
import com.ouzan.ozontest.core.llm.PromptLibrary;
import com.ouzan.ozontest.core.log.LogSteps;
import com.ouzan.ozontest.core.model.ProductFacts;
import com.ouzan.ozontest.core.model.RussianCopy;
import com.ouzan.ozontest.core.model.UnderstandResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 俄语文案服务：LLM 生成 + 数据化模板兜底。
 * 尺寸缺失时 sizeLine 强制为「Размеры уточняются」。
 */
@Service
public class CopyService {

    @Autowired
    private LlmService llm;

    @Autowired
    private CallLogService logs;

    public RussianCopy generate(ProductFacts facts, UnderstandResult understand) {
        if (llm.available()) {
            String sp = JSON.GSON.toJson(understand == null ? new ArrayList<UnderstandResult.SellingPoint>() : understand.sellingPoints);
            LlmService.LlmResult<RussianCopy> r =
                    llm.chatJson("copy", PromptLibrary.copySystem(), PromptLibrary.copyUser(facts, sp), RussianCopy.class);
            if (r.ok && r.value != null && r.value.title != null) {
                RussianCopy c = r.value;
                if (c.bullets == null) c.bullets = new ArrayList<String>();

                // 硬过滤：模型会把 1688 原名里的中文品牌（走走看）和货号（730皮革）抄进俄语，
                // prompt 里的「不得出现中文」管不住，这里必须再扫一遍
                List<String> dirty = RuTextGuard.sanitize(c, facts);
                if (!dirty.isEmpty()) {
                    logs.event(logs.begin(LogSteps.COPY, "copy.cjk-filtered")
                            .status("WARN")
                            .f("out.fields", String.join(",", dirty))
                            .detail("文案含中文，已过滤：" + String.join("、", dirty)));
                }
                if (c.description == null || c.description.trim().isEmpty()) {
                    c.description = template(facts).description;
                }
                fillBullets(c, facts);

                // 尺寸缺失时强制纠正，避免模型自作主张写数值
                c.ensureSizeLine(facts);
                c.engine = r.engine;
                c.elapsedMs = r.elapsedMs;
                return c;
            }
            RussianCopy t = template(facts);
            t.engine = "template";
            // 以前这里把 r.error 直接丢弃，导致「为什么是模板文案」完全查不到
            logs.event(logs.begin(LogSteps.COPY, "copy.degrade")
                    .status("WARN")
                    .f("out.degrade", "LLM 调用失败：" + (r.error == null ? "未知原因" : r.error))
                    .f("out.ok", r.ok)
                    .f("out.elapsedMs", r.elapsedMs)
                    .detail("俄语文案降级为模板"));
            return t;
        }
        return template(facts);
    }

    public RussianCopy template(ProductFacts f) {
        return template(f, null);
    }

    /** bullets 不足 5 条时用模板补齐，超过 5 条截断，保证图上文案条数固定 */
    private void fillBullets(RussianCopy c, ProductFacts facts) {
        if (c.bullets == null) c.bullets = new ArrayList<String>();
        if (c.bullets.size() < 5) {
            RussianCopy t = template(facts);
            for (String b : t.bullets) {
                if (c.bullets.size() >= 5) break;
                if (!c.bullets.contains(b)) c.bullets.add(b);
            }
        }
        if (c.bullets.size() > 5) {
            c.bullets = new ArrayList<String>(c.bullets.subList(0, 5));
        }
    }

    public RussianCopy template(ProductFacts f, UnderstandResult u) {
        RussianCopy c = new RussianCopy();
        c.engine = "template";

        String cat = RuGlossary.category(f.title, f.sourceCategory);
        String top = RuGlossary.topAttributePhrase(f);
        c.title = (cat + (top.isEmpty() ? "" : " " + top)).trim();

        // bullets：优先复用已确认卖点（俄语），再补中性短语，绝不含中文或参数断言
        if (u != null && u.sellingPoints != null) {
            for (UnderstandResult.SellingPoint sp : u.sellingPoints) {
                if (c.bullets.size() >= 4) break;
                if (ruSafe(sp.pointRu) && !c.bullets.contains(sp.pointRu)) {
                    c.bullets.add(sp.pointRu.trim());
                }
            }
        }
        for (String s : NEUTRAL_RU) {
            if (c.bullets.size() >= 5) break;
            if (!c.bullets.contains(s)) c.bullets.add(s);
        }
        while (c.bullets.size() < 5) {
            c.bullets.add("Уточните характеристики у продавца");
        }
        if (c.bullets.size() > 5) {
            c.bullets = new ArrayList<String>(c.bullets.subList(0, 5));
        }

        // 关键词：品类词 + 属性短语 + 通用长尾，不写未采集到的参数
        String catLower = cat.toLowerCase();
        c.keywords.add(catLower);
        for (String ru : topRu(f, 4)) {
            String kw = catLower + " " + ru;
            if (!c.keywords.contains(kw)) c.keywords.add(kw);
        }
        for (String extra : new String[]{"для дома", "подарок", "купить", "новинка", "для кухни"}) {
            if (c.keywords.size() >= 10) break;
            String kw = catLower + " " + extra;
            if (!c.keywords.contains(kw)) c.keywords.add(kw);
        }
        if (c.keywords.size() > 10) {
            c.keywords = new ArrayList<String>(c.keywords.subList(0, 10));
        }

        // 描述：只用标题品类 + 术语表命中的属性，尺寸缺失统一写「Размеры уточняются」
        StringBuilder d = new StringBuilder();
        d.append(cat);
        String phrase = RuGlossary.topAttributePhrase(f);
        if (!phrase.isEmpty()) d.append(": ").append(phrase);
        d.append(". ");
        if (ruSafe(f.title) && f.title != null && !f.title.trim().isEmpty()) {
            d.append("Модель: ").append(f.title.trim()).append(". ");
        } else {
            d.append("Подходит для повседневного использования. ");
        }
        d.append("Размеры уточняются.");
        c.description = d.toString().replaceAll("\\s+", " ").trim();

        c.sizeLine = "Размеры уточняются";
        c.ensureSizeLine(f);
        return c;
    }

    private static final String[] NEUTRAL_RU = {
            "Подходит для повседневного использования",
            "Практичный дизайн для дома",
            "Уточните характеристики у продавца"
    };

    /** 俄语可用：必须含西里尔字母、不含中文、不含 UNKNOWN */
    private static boolean ruSafe(String s) {
        if (s == null || s.trim().isEmpty()) return false;
        if ("UNKNOWN".equalsIgnoreCase(s.trim())) return false;
        boolean hasCyrillic = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= 0x0400 && ch <= 0x04FF) hasCyrillic = true;
            if (ch >= 0x4E00 && ch <= 0x9FA5) return false;
        }
        return hasCyrillic;
    }

    private static java.util.List<String> topRu(ProductFacts f, int n) {
        java.util.List<String> out = new ArrayList<String>();
        for (java.util.Map.Entry<String, String> e : f.strongAttributes().entrySet()) {
            if (out.size() >= n) break;
            String ru = RuGlossary.phrase(e.getKey(), e.getValue());
            if (ru == null || ru.trim().isEmpty()) continue;
            if (!ruSafe(ru)) continue;
            out.add(ru);
        }
        return out;
    }

    private static boolean isKnown(String v) {
        return v != null && !v.trim().isEmpty() && !"UNKNOWN".equalsIgnoreCase(v.trim());
    }

    /** 渲染成页面可读文本 */
    public String render(ProductFacts facts, RussianCopy c) {
        StringBuilder sb = new StringBuilder();
        sb.append("【俄语文案】\n");
        sb.append("引擎：").append(c.engine);
        if (c.elapsedMs > 0) sb.append("　耗时：").append(c.elapsedMs).append(" ms");
        sb.append("\n========================================\n\n");
        sb.append("标题：\n").append(nvl(c.title)).append("\n\n");
        sb.append("卖点（").append(c.bullets == null ? 0 : c.bullets.size()).append(" 条）：\n");
        if (c.bullets != null) {
            int i = 1;
            for (String b : c.bullets) {
                sb.append("  ").append(i++).append(". ").append(b).append("\n");
            }
        }
        sb.append("\n关键词：\n  ");
        if (c.keywords != null) {
            sb.append(String.join(" · ", c.keywords));
        }
        sb.append("\n\n描述：\n").append(nvl(c.description)).append("\n\n");
        sb.append("尺寸说明：").append(nvl(c.sizeLine));
        if (facts.dimensions.allUnknown()) {
            sb.append("　（本体尺寸未提供，按题目要求不得标注具体数值）");
        }
        sb.append("\n");
        return sb.toString();
    }

    private static String nvl(String v) {
        return v == null ? "" : v;
    }
}
