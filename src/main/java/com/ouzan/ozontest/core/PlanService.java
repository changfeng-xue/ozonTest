package com.ouzan.ozontest.core;

import com.ouzan.ozontest.core.llm.LlmService;
import com.ouzan.ozontest.core.llm.PromptLibrary;
import com.ouzan.ozontest.core.model.ImageShotPlan;
import com.ouzan.ozontest.core.model.ProductFacts;
import com.ouzan.ozontest.core.model.UnderstandResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 套图规划服务：LLM 规划 + 6 张固定结构模板兜底。
 * 无论哪条路径，都会强制复用尺寸图约束（只允许「Размеры уточняются」）。
 */
@Service
public class PlanService {

    @Autowired
    private LlmService llm;

    public ImageShotPlan plan(ProductFacts facts, UnderstandResult understand) {
        ImageShotPlan plan = null;
        String engine = "template";
        long elapsed = 0;
        String error = null;

        if (llm.available()) {
            String sp = JSON.GSON.toJson(understand == null ? new ArrayList<UnderstandResult.SellingPoint>() : understand.sellingPoints);
            LlmService.LlmResult<ImageShotPlan> r =
                    llm.chatJson("plan", PromptLibrary.planSystem(), PromptLibrary.planUser(facts, sp), ImageShotPlan.class);
            if (r.ok && r.value != null && r.value.validate() == null) {
                plan = r.value;
                engine = r.engine;
                elapsed = r.elapsedMs;
            } else {
                error = r.ok ? "LLM 返回结构不合格" : r.error;
            }
        }

        if (plan == null) {
            plan = template(facts, understand);
            if (error != null) {
                plan.globalStyle = plan.globalStyle + " | 注：LLM 规划失败已回退模板（" + error + "）";
            }
        }

        plan.engine = engine;
        plan.elapsedMs = elapsed;
        plan.enforceSizeShotRule();
        return plan;
    }

    public ImageShotPlan template(ProductFacts f, UnderstandResult u) {
        ImageShotPlan plan = new ImageShotPlan();
        plan.globalStyle = "clean studio product photography, soft diffused light, light gray seamless background, "
                + "consistent color grading across the whole set, generous white space, no clutter";

        // 品类词只能来自标题/类目推断，禁止沿用保温杯的固定写法
        String cat = RuGlossary.category(f.title, f.sourceCategory);
        String catUp = cat == null || cat.isEmpty() ? "ТОВАР ДЛЯ ДОМА" : cat.toUpperCase();

        // 副标题只能来自「术语表命中」的属性，未命中就留空——中文绝不能进图上文字
        List<String> ruPhrases = ruPhrases(f, 3);
        String sub1 = ruPhrases.size() > 0 ? ruPhrases.get(0) : "";
        String sub2 = ruPhrases.size() > 1 ? ruPhrases.get(1) : "";
        String sub3 = ruPhrases.size() > 2 ? ruPhrases.get(2) : "";

        ImageShotPlan.Shot s1 = new ImageShotPlan.Shot("01", "main",
                "完整商品主体 + 核心卖点，画面干净聚焦", catUp);
        s1.ruSubline = sub1;
        s1.visualDirection = "hero shot, product centered, front view, slight 3/4 angle, generous empty space around product";
        s1.background = "light gray seamless background";
        s1.props = new ArrayList<String>();
        plan.shots.add(s1);

        ImageShotPlan.Shot s2 = new ImageShotPlan.Shot("02", "detail",
                "局部工艺与材质纹理细节", "КАЧЕСТВЕННЫЕ МАТЕРИАЛЫ");
        s2.ruSubline = materialRu(f);
        s2.visualDirection = "macro close-up on material texture, surface finish and edge craftsmanship, shallow depth of field";
        s2.background = "soft gradient light background";
        plan.shots.add(s2);

        ImageShotPlan.Shot s3 = new ImageShotPlan.Shot("03", "selling_point",
                "核心优势可视化", "ПРЕИМУЩЕСТВА");
        s3.ruSubline = sub2;
        s3.visualDirection = "product on the right, clean text block on the left listing 2 verified benefits";
        s3.background = "light gray seamless background";
        plan.shots.add(s3);

        ImageShotPlan.Shot s4 = new ImageShotPlan.Shot("04", "function",
                "真实使用方式", "УДОБНО ИСПОЛЬЗОВАТЬ");
        s4.ruSubline = sub3;
        s4.visualDirection = "product in realistic use, hands operating it naturally, blurred neutral background";
        s4.background = "blurred neutral home interior";
        plan.shots.add(s4);

        ImageShotPlan.Shot s5 = new ImageShotPlan.Shot("05", "size",
                "尺寸标注（本体尺寸缺失，仅占位说明）", "Размеры уточняются");
        s5.ruSubline = "";
        s5.visualDirection = "product front view centered with dashed measurement guide lines and empty labels";
        s5.background = "white seamless background";
        s5.textOnImage = true;
        s5.mustNotDo = new ArrayList<String>();
        s5.mustNotDo.add("no numeric dimension values");
        s5.mustNotDo.add("only text allowed is «Размеры уточняются»");
        plan.shots.add(s5);

        ImageShotPlan.Shot s6 = new ImageShotPlan.Shot("06", "scene",
                "真实使用场景", "ДЛЯ ДОМА");
        s6.ruSubline = "";
        s6.visualDirection = "lifestyle scene, product placed naturally in its intended setting, warm morning light";
        s6.background = "warm home interior";
        plan.shots.add(s6);

        return plan;
    }

    /** 取前 n 条「有俄语表述」的强证据属性；未命中术语表的直接跳过 */
    private static List<String> ruPhrases(ProductFacts f, int n) {
        List<String> out = new ArrayList<String>();
        for (Map.Entry<String, String> e : f.strongAttributes().entrySet()) {
            if (out.size() >= n) break;
            String ru = RuGlossary.phrase(e.getKey(), e.getValue());
            if (ru == null || ru.trim().isEmpty()) continue;
            if (containsCjk(ru)) continue;
            out.add(ru);
        }
        return out;
    }

    /** 材质类表述：专供细节图副标题 */
    private static String materialRu(ProductFacts f) {
        String[] keys = {"材质", "锅体", "锅底", "内胆", "外壳", "表面"};
        for (String k : keys) {
            String v = f.attr(k);
            if (v == null || v.trim().isEmpty()) continue;
            String ru = RuGlossary.phrase(k, v);
            if (ru == null || ru.trim().isEmpty()) continue;
            if (containsCjk(ru)) continue;
            return ru;
        }
        return "";
    }

    /** 图上文字红线：出现中文即视为不可用 */
    static boolean containsCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            Character.UnicodeScript sc = Character.UnicodeScript.of(s.charAt(i));
            if (sc == Character.UnicodeScript.HAN) return true;
        }
        return false;
    }

    private static String nvl(String v, String def) {
        return (v == null || v.trim().isEmpty() || "UNKNOWN".equalsIgnoreCase(v)) ? def : v;
    }

    /** 渲染成页面可读文本 */
    public String render(ProductFacts facts, ImageShotPlan plan) {
        StringBuilder sb = new StringBuilder();
        sb.append("【套图规划】\n");
        sb.append("引擎：").append(plan.engine);
        if (plan.elapsedMs > 0) sb.append("　耗时：").append(plan.elapsedMs).append(" ms");
        sb.append("\n========================================\n\n");
        sb.append("整体风格：").append(nvl(plan.globalStyle, "—")).append("\n\n");
        sb.append("规划共 ").append(plan.shots.size()).append(" 张：\n\n");
        int i = 1;
        for (ImageShotPlan.Shot s : plan.shots) {
            sb.append(i++).append(". [").append(s.shotId).append("] ")
                    .append(typeZh(s.type)).append("（").append(s.type).append("）\n");
            sb.append("   表达目标：").append(nvl(s.goalZh, "—")).append("\n");
            sb.append("   俄语标题：").append(nvl(s.ruHeadline, "—")).append("\n");
            if (s.ruSubline != null && !s.ruSubline.isEmpty()) {
                sb.append("   俄语副标题：").append(s.ruSubline).append("\n");
            }
            sb.append("   画面方向：").append(nvl(s.visualDirection, "—")).append("\n");
            sb.append("   使用参考图：").append(s.needReferenceImage ? "是" : "否")
                    .append("；图上文字：").append(s.textOnImage ? "是" : "否").append("\n");
            if (s.isSizeShot()) {
                sb.append("   ⚠ 尺寸图约束：本体尺寸缺失，图上仅允许「Размеры уточняются」，禁止出现任何数值\n");
            }
            sb.append("\n");
        }
        sb.append("规划理由：按 Ozon 详情页常见顺序组织，主图负责搜索列表点击，细节与卖点补充信任，")
                .append("功能与场景说明真实用途，尺寸图因本体尺寸缺失仅做占位说明，避免编造。\n");
        return sb.toString();
    }

    public static String typeZh(String type) {
        if (type == null) return "未知";
        switch (type) {
            case "main": return "主图（首图）";
            case "detail": return "细节图";
            case "selling_point": return "卖点图";
            case "function": return "功能图";
            case "size": return "尺寸图";
            case "scene": return "场景图";
            default: return type;
        }
    }
}
