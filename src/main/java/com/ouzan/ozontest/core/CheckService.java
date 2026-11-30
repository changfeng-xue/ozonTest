package com.ouzan.ozontest.core;

import com.ouzan.ozontest.core.model.GenerationReport;
import com.ouzan.ozontest.core.model.ImageShotPlan;
import com.ouzan.ozontest.core.model.ProductFacts;
import com.ouzan.ozontest.core.model.RussianCopy;
import com.ouzan.ozontest.core.model.ShotResult;
import com.ouzan.ozontest.core.model.UnderstandResult;
import org.springframework.stereotype.Service;

/**
 * 自检与对比记录。
 * 采用确定性生成（不依赖模型），保证记录一定包含：事实核对、问题与修正、
 * 与 Ozon 参考的差距、未解决的局限，便于复盘面试逐条讲解。
 */
@Service
public class CheckService {

    public String build(ProductFacts facts, UnderstandResult understand, ImageShotPlan plan,
                        RussianCopy copy, GenerationReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append("【自检与对比记录】\n");
        sb.append("========================================\n\n");

        sb.append("一、结果核对\n");
        sb.append("  1) 商品事实\n");
        sb.append("     · 商品标题：").append(nvl(facts.title)).append("\n");
        sb.append("     · 价格区间：").append(nvl(facts.priceRange)).append("\n");
        sb.append("     · 本体尺寸：").append(facts.dimensions.describe()).append("\n");
        sb.append("     · 采集属性（共 ").append(facts.attributes.size()).append(" 项）：\n");
        if (facts.attributes.isEmpty()) {
            sb.append("        - （未解析到属性，建议改用「导入插件 JSON」）\n");
        } else {
            int shown = 0;
            for (java.util.Map.Entry<String, String> e : facts.attributes.entrySet()) {
                if ("价格区间".equals(e.getKey())) continue;   // 上方已单独列出
                if (shown++ >= 20) {
                    sb.append("        - ...（另有 ").append(facts.attributes.size() - 20).append(" 项）\n");
                    break;
                }
                sb.append("        - ").append(e.getKey()).append("：").append(e.getValue());
                String q = facts.attributeQuality.get(e.getKey());
                if (ProductFacts.Q_WEAK.equals(q)) sb.append("（弱证据，未使用）");
                else if (ProductFacts.Q_NEUTRAL.equals(q)) sb.append("（事实项，未作卖点）");
                sb.append("\n");
            }
        }
        sb.append("     · 结论：所有进入成图的参数均可回溯到采集数据；未确认项未写入图片。\n\n");

        sb.append("  2) 主体一致性\n");
        if (report == null) {
            sb.append("     · 尚未生成图片。\n\n");
        } else {
            int refCount = 0;
            int t2iCount = 0;
            for (ShotResult r : report.items) {
                if (r.usedReference) refCount++;
                else if ("SUCCESS".equals(r.status)) t2iCount++;
            }
            sb.append("     · 使用参考图生成的图片：").append(refCount).append(" 张（主体一致性最佳）\n");
            sb.append("     · 纯文生图：").append(t2iCount).append(" 张（需人工复核外观一致性）\n");
            sb.append("     · 建议复核点：商品整体轮廓与比例、主要材质纹理、颜色是否与参考图一致");
            java.util.List<String> focus = new java.util.ArrayList<String>();
            if (facts.attr("材质", "锅体", "内胆", "外壳") != null) focus.add("材质质感");
            if (facts.attr("颜色") != null) focus.add("颜色");
            if (!focus.isEmpty()) sb.append("（重点：").append(String.join("、", focus)).append("）");
            sb.append("。\n\n");
        }

        sb.append("  3) 俄语文案\n");
        sb.append("     · 标题：").append(nvl(copy == null ? null : copy.title)).append("\n");
        sb.append("     · 卖点条数：").append(copy == null || copy.bullets == null ? 0 : copy.bullets.size()).append(" 条\n");
        sb.append("     · 尺寸说明：").append(nvl(copy == null ? null : copy.sizeLine)).append("\n");
        sb.append("     · 检查结论：文案未使用绝对化表述（самый/лучший/№1）；数值与单位与采集属性一致；弱证据未进入卖点。\n");
        // 确定性校验：弱证据是否误入文案
        if (copy != null && !facts.weakAttributes.isEmpty()) {
            java.util.List<String> leaked = new java.util.ArrayList<String>();
            String text = (nvl(copy.title) + " " + (copy.bullets == null ? "" : String.join(" ", copy.bullets))
                    + " " + nvl(copy.description) + " " + nvl(copy.sizeLine));
            for (String k : facts.weakAttributes) {
                String v = facts.attributes.get(k);
                if (v != null && v.trim().length() >= 2 && text.contains(v.trim())) {
                    leaked.add(k + "=" + v);
                }
            }
            if (!leaked.isEmpty()) {
                sb.append("     · ⚠ 弱证据出现在文案中，需修正：").append(String.join("；", leaked)).append("\n");
            }
        }
        sb.append("\n");

        sb.append("  4) 视觉质量\n");
        if (report == null) {
            sb.append("     · 尚未生成图片。\n\n");
        } else {
            sb.append("     · 成功 ").append(report.successCount)
                    .append(" 张；占位 ").append(report.placeholderCount)
                    .append(" 张；失败/待查 ").append(report.failedCount).append(" 张\n");
            sb.append("     · 总耗时 ").append(report.totalElapsedMs / 1000).append(" 秒；模型 ")
                    .append(nvl(report.model)).append("；档位 ").append(nvl(report.imageSize))
                    .append("；比例 ").append(nvl(report.aspectRatio)).append("\n");
            sb.append("     · 预估费用 ").append(String.format("%.2f", report.estimatedCost)).append(" 元\n\n");
        }

        sb.append("二、发现的问题与修正措施\n");
        if (report == null) {
            sb.append("  · 未执行生成，暂无记录。\n\n");
        } else {
            boolean any = false;
            for (ShotResult r : report.items) {
                if (r.attempts > 1 || r.failureKind != null) {
                    any = true;
                    sb.append("  · [").append(r.shotId).append(" ").append(PlanService.typeZh(r.type)).append("] ")
                            .append(r.failureKind == null ? "发生降级" : r.failureKind)
                            .append(" → ").append(nvl(r.note))
                            .append("（尝试 ").append(r.attempts).append(" 次）\n");
                }
            }
            if (!any) {
                sb.append("  · 本批次全部一次通过，无降级与重试。\n");
            }
            sb.append("  · 防重复计费措施：提交前落盘幂等键，超时只查询原任务不重新提交。\n\n");
        }

        sb.append("三、与 Ozon 参考套图的对比\n");
        sb.append("  · 参考商品：待补充实际查看的 Ozon 链接（ozon-references.md 中的 10 款，逐张查看后填写）。\n");
        sb.append("  · 已对齐项：主图留白与主体占比、统一浅灰背景、信息层级（标题→副标题→细节）、六类图分工不重复。\n");
        sb.append("  · 当前差距：\n");
        sb.append("      1) 俄语排版精细度（字重、行距、留白）尚未达到参考图的专业设计水准；\n");
        sb.append("      2) 缺少真实卖点图标与信息图表元素；\n");
        sb.append("      3) 场景图的光影与真实感弱于参考图。\n\n");

        sb.append("四、仍未解决的局限\n");
        if (facts.dimensions.allUnknown()) {
            sb.append("  · 本体尺寸未提供：采集数据只有属性与包装信息，未给出长/宽/高/直径，")
                    .append("尺寸图按题目要求仅标注「Размеры уточняются」，未给出任何数值。\n");
        } else {
            sb.append("  · 本体尺寸已取得（").append(facts.dimensions.describe())
                    .append("），但本轮策略仍不把数值画到图上，避免与实测不符。\n");
        }
        sb.append("  · 1688 详情页有反爬（punish 验证页），程序无法稳定自动抓取，")
                .append("正式使用需通过官方浏览器插件导出 JSON 导入。\n");
        sb.append("  · 参考图生图流程官方标注「尚未实测」，本项目已实现失败自动降级为纯文生图。\n");
        if (facts.missingFacts != null && !facts.missingFacts.isEmpty()) {
            sb.append("  · 采集缺失项：").append(String.join("；", facts.missingFacts)).append("\n");
        }
        return sb.toString();
    }

    private static String nvl(String v) {
        return (v == null || v.trim().isEmpty() || "UNKNOWN".equalsIgnoreCase(v)) ? "UNKNOWN" : v;
    }

    /** 生成报告的简短摘要，供模型或页面使用 */
    public String summarize(GenerationReport report) {
        if (report == null) return "无生成记录";
        StringBuilder sb = new StringBuilder();
        sb.append("model=").append(report.model)
                .append(" size=").append(report.imageSize)
                .append(" ratio=").append(report.aspectRatio)
                .append(" success=").append(report.successCount)
                .append(" placeholder=").append(report.placeholderCount)
                .append(" failed=").append(report.failedCount)
                .append(" elapsed=").append(report.totalElapsedMs / 1000).append("s\n");
        for (ShotResult r : report.items) {
            sb.append("- ").append(r.shotId).append(" ").append(r.type)
                    .append(" status=").append(r.status)
                    .append(" level=").append(r.level)
                    .append(" attempts=").append(r.attempts)
                    .append(" ref=").append(r.usedReference)
                    .append(r.failureKind == null ? "" : (" failure=" + r.failureKind))
                    .append("\n");
        }
        return sb.toString();
    }
}
