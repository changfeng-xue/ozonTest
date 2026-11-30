package com.ouzan.ozontest.core;

import com.ouzan.ozontest.core.llm.LlmService;
import com.ouzan.ozontest.core.llm.PromptLibrary;
import com.ouzan.ozontest.core.model.ProductFacts;
import com.ouzan.ozontest.core.model.UnderstandResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 商品理解服务。
 * 优先调用聊天模型；未配置 Key、网络失败或 JSON 不合约时，用基于事实的数据化模板兜底，
 * 并在结果里标明引擎来源，避免"看起来成功实则空壳"。
 *
 * 通用性：所有输出都以 ProductFacts.attributes 为依据，不再假定商品是保温杯。
 * 弱证据属性（否/无/咨询客服）不参与卖点生成——它们不是「优点」，只是「未提供」。
 */
@Service
public class UnderstandService {

    /** 卖点优先级：命中越靠前越适合当卖点（与品类无关的通用排序） */
    private static final List<String> KEY_PRIORITY = Arrays.asList(
            "材质", "内胆", "锅体", "锅底", "外壳", "功能", "特色", "保温",
            "容量", "规格", "适用", "工艺", "风格", "颜色", "产地", "定制", "重量", "尺寸");

    @Autowired
    private LlmService llm;

    public UnderstandResult understand(ProductFacts facts) {
        if (llm.available()) {
            LlmService.LlmResult<UnderstandResult> r =
                    llm.chatJson("understand", PromptLibrary.understandSystem(),
                            PromptLibrary.understandUser(facts), UnderstandResult.class);
            if (r.ok && r.value != null) {
                UnderstandResult ur = r.value;
                ur.engine = r.engine;
                ur.elapsedMs = r.elapsedMs;
                if (ur.missingFacts == null) ur.missingFacts = new ArrayList<String>();
                // LLM 偶尔漏填人群/场景，用数据化推断补上，避免页面显示"待确认"
                if (ur.targetAudience == null || ur.targetAudience.trim().isEmpty()) {
                    ur.targetAudience = pickAudience(facts);
                }
                if (ur.useScenarios == null || ur.useScenarios.isEmpty()) {
                    ur.useScenarios = pickScenarios(facts);
                }
                if (ur.cautions == null) ur.cautions = new ArrayList<String>();
                for (String m : facts.missingFacts) {
                    if (!ur.missingFacts.contains(m)) ur.missingFacts.add(m);
                }
                // 兜底保证：尺寸确实缺失时必须出现告警
                if (facts.dimensions.allUnknown() && ur.cautions != null) {
                    boolean has = false;
                    for (String c : ur.cautions) {
                        if (c != null && c.contains("尺寸")) has = true;
                    }
                    if (!has) ur.cautions.add("本体尺寸未提供，尺寸图不得标注数值");
                }
                return ur;
            }
            // 失败则走模板，并把失败原因带到页面
            UnderstandResult fallback = template(facts);
            fallback.engine = "template";
            fallback.cautions.add("LLM 调用失败：" + safe(r.error));
            return fallback;
        }
        return template(facts);
    }

    /** 模板兜底：完全基于 facts 生成，不编造任何内容 */
    public UnderstandResult template(ProductFacts f) {
        UnderstandResult r = new UnderstandResult();
        r.engine = "template";

        r.sellingPoints.addAll(buildSellingPoints(f));
        r.targetAudience = pickAudience(f);
        r.useScenarios.addAll(pickScenarios(f));

        if (f.dimensions.allUnknown()) {
            r.cautions.add("本体尺寸未提供，尺寸图不得标注数值，只能标「Размеры уточняются」");
        } else {
            r.cautions.add("尺寸数据须与采集页面一致，不得改写单位");
        }
        r.cautions.add("不得宣称未经证实的认证、检测报告或销量");
        if (!f.weakAttributes.isEmpty()) {
            r.cautions.add("存在 " + f.weakAttributes.size() + " 个弱证据属性（"
                    + String.join("、", f.weakAttributes) + "），不得作为卖点或写入图片");
        }
        if (f.attributes.isEmpty()) {
            r.cautions.add("未解析到任何属性，模板兜底无法生成卖点，建议改用「导入插件 JSON」重新采集");
        }
        if ("template".equals(r.engine)) {
            r.cautions.add("当前为模板兜底（未调用大模型），俄语表述建议人工复核");
        }

        r.missingFacts.addAll(f.missingFacts);
        return r;
    }

    /**
     * 按属性生成卖点：只取强证据，按 KEY_PRIORITY 排序取前 4 条。
     * 俄语只使用术语表命中的表述，未命中则跳过该条，绝不让中文流到图上。
     */
    private List<UnderstandResult.SellingPoint> buildSellingPoints(ProductFacts f) {
        List<UnderstandResult.SellingPoint> out = new ArrayList<UnderstandResult.SellingPoint>();
        Map<String, String> strong = f.strongAttributes();
        if (strong.isEmpty()) {
            return out;
        }

        List<String> keys = new ArrayList<String>(strong.keySet());
        final Map<String, Integer> rank = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            int best = KEY_PRIORITY.size() + 1;
            for (int p = 0; p < KEY_PRIORITY.size(); p++) {
                if (k.contains(KEY_PRIORITY.get(p))) {
                    best = p;
                    break;
                }
            }
            rank.put(k, best * 1000 + i);   // 同优先级保持采集顺序
        }
        keys.sort((a, b) -> rank.get(a) - rank.get(b));

        int idx = 0;
        for (String k : keys) {
            if (out.size() >= 4) break;
            String v = strong.get(k);
            String ru = RuGlossary.phrase(k, v);
            if (ru == null || ru.trim().isEmpty()) continue;   // 未命中术语表：宁缺勿造
            idx++;
            out.add(new UnderstandResult.SellingPoint(
                    "SP" + idx,
                    k + "：" + v,
                    ru,
                    "属性：" + k + " = " + v,
                    idx <= 2 ? "high" : "medium"));
        }

        if (out.isEmpty()) {
            out.add(new UnderstandResult.SellingPoint("SP1",
                    "商品标题：" + (f.title == null ? "待确认" : f.title),
                    "Уточните характеристики у продавца",
                    "仅标题可用，无属性证据", "low"));
        }
        return out;
    }

    /** 目标人群：按标题与属性信号判断，兜底通用表述 */
    private String pickAudience(ProductFacts f) {
        String t = (f.title == null ? "" : f.title) + " " + join(f.attributes.keySet())
                + " " + join(f.attributes.values());
        if (containsAny(t, "礼品", "定制", "LOGO", "开业", "乔迁", "赠")) {
            return "企业礼品与批发采购、个人礼赠人群";
        }
        if (containsAny(t, "锅", "厨", "烘焙", "餐具", "炉")) {
            return "家庭厨房用户、小型餐饮商户";
        }
        if (containsAny(t, "杯", "壶", "保温")) {
            return "通勤与办公人群、户外出行用户";
        }
        if (containsAny(t, "收纳", "家居", "清洁")) {
            return "家庭日常收纳与整理需求人群";
        }
        return "通用消费人群（以标题品类为准）";
    }

    /** 使用场景：最多 3 条，全部来自属性信号 */
    private List<String> pickScenarios(ProductFacts f) {
        String t = (f.title == null ? "" : f.title) + " " + join(f.attributes.values());
        List<String> out = new ArrayList<String>();
        if (containsAny(t, "锅", "厨", "炉", "烹饪")) {
            out.add("家庭日常烹饪");
            out.add("聚餐与商用后厨");
        } else if (containsAny(t, "杯", "壶", "保温", "饮水")) {
            out.add("办公室日常饮水");
            out.add("通勤与户外出行");
        } else {
            out.add("日常家用");
        }
        if (containsAny(t, "定制", "礼", "LOGO")) {
            out.add("企业礼品与团购定制");
        }
        return out.size() > 3 ? out.subList(0, 3) : out;
    }

    private static boolean containsAny(String text, String... words) {
        if (text == null) return false;
        for (String w : words) {
            if (text.contains(w)) return true;
        }
        return false;
    }

    private static String join(Iterable<String> it) {
        StringBuilder sb = new StringBuilder();
        if (it == null) return "";
        for (String s : it) {
            if (s == null) continue;
            sb.append(s).append(" ");
        }
        return sb.toString();
    }

    private static String nvl(String v, String def) {
        return (v == null || v.trim().isEmpty() || "UNKNOWN".equalsIgnoreCase(v)) ? def : v;
    }

    private static String safe(String s) {
        return s == null ? "未知原因" : s;
    }

    /** 把理解结果渲染成页面可读文本 */
    public String render(ProductFacts facts, UnderstandResult r) {
        StringBuilder sb = new StringBuilder();
        sb.append("【商品理解结果】\n");
        sb.append("引擎：").append(r.engine);
        if (r.elapsedMs > 0) sb.append("　耗时：").append(r.elapsedMs).append(" ms");
        sb.append("\n========================================\n\n");

        // ---------- 一、基础信息 ----------
        sb.append("一、基础信息（来源：").append(sourceLabel(facts.sourceType)).append("）\n");
        sb.append("  · 商品标题：").append(facts.title).append("\n");
        sb.append("  · 商品链接：").append(facts.sourceUrl == null ? "—" : facts.sourceUrl).append("\n");
        sb.append("  · 价格区间：").append(nvl(facts.priceRange, "待确认")).append("\n");
        if (facts.sourceCategory != null && !facts.sourceCategory.trim().isEmpty()) {
            sb.append("  · 类目：").append(facts.sourceCategory.trim()).append("\n");
        }
        sb.append("  · 本体尺寸：").append(facts.dimensions.describe()).append("\n");
        sb.append("  · 商品图片：").append(facts.imageUrls.size()).append(" 张\n\n");

        // ---------- 二、属性表（全量，随品类自适应） ----------
        sb.append("二、属性表（共 ").append(facts.attributes.size()).append(" 项，按采集顺序）\n");
        if (facts.attributes.isEmpty()) {
            sb.append("  · （未解析到任何属性，请改用「导入插件 JSON」）\n");
        } else {
            for (Map.Entry<String, String> e : facts.attributes.entrySet()) {
                if ("价格区间".equals(e.getKey())) continue;   // 基础信息里已单独列出，避免重复
                sb.append("  · ").append(e.getKey()).append("：").append(e.getValue());
                String q = facts.attributeQuality.get(e.getKey());
                if (ProductFacts.Q_WEAK.equals(q)) {
                    sb.append("　←（弱证据，未提供有效值，不可作为卖点）");
                } else if (ProductFacts.Q_NEUTRAL.equals(q)) {
                    sb.append("　←（事实项，不作卖点）");
                }
                sb.append("\n");
            }
        }
        sb.append("\n");

        // ---------- 三、核心卖点 ----------
        sb.append("三、核心卖点（仅取自强证据属性）\n");
        if (r.sellingPoints == null || r.sellingPoints.isEmpty()) {
            sb.append("  · （无可用强证据属性，暂不生成卖点）\n");
        } else {
            for (UnderstandResult.SellingPoint sp : r.sellingPoints) {
                sb.append("  [").append(sp.id).append("] ").append(sp.pointZh).append("\n");
                sb.append("       俄语：").append(sp.pointRu).append("\n");
                sb.append("       依据：").append(sp.evidence)
                        .append("（置信度 ").append(sp.confidence).append("）\n");
            }
        }
        sb.append("\n");

        // ---------- 四、人群与场景 ----------
        sb.append("四、目标人群与场景（建议，非采集事实）\n");
        sb.append("  · 目标人群：").append(r.targetAudience == null ? "待确认" : r.targetAudience).append("\n");
        if (r.useScenarios != null) {
            for (String s : r.useScenarios) {
                sb.append("  · 场景：").append(s).append("\n");
            }
        }
        sb.append("\n");

        // ---------- 五、注意事项 ----------
        sb.append("五、注意事项 / 不得宣称\n");
        if (r.cautions != null) {
            for (String c : r.cautions) {
                sb.append("  · ").append(c).append("\n");
            }
        }

        // ---------- 六、缺失项 ----------
        sb.append("\n六、缺失或无法确认的信息\n");
        if (facts.missingFacts.isEmpty()) {
            sb.append("  · 无\n");
        } else {
            for (String m : facts.missingFacts) {
                sb.append("  · ").append(m).append("\n");
            }
        }

        // ---------- 七、来源依据 ----------
        sb.append("\n七、来源依据明细（供复盘核对）\n");
        if (facts.sources.isEmpty()) {
            sb.append("  · 无结构化来源记录\n");
        } else {
            for (ProductFacts.Source s : facts.sources) {
                sb.append("  · ").append(s.field).append(" ← ").append(s.evidence).append("\n");
            }
        }
        return sb.toString();
    }

    private static String sourceLabel(String type) {
        if ("sample".equals(type)) return "内置示例数据（1688 商品百科页 + 商品主图）";
        if ("plugin".equals(type)) return "官方插件导出 JSON";
        if ("auto".equals(type)) return "自动抓取";
        return type == null ? "未知" : type;
    }
}
