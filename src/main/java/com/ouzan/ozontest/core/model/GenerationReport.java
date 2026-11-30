package com.ouzan.ozontest.core.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 一批生成的汇总报告，用于页面展示、自检说明与复盘。
 */
public class GenerationReport {

    public String batchId;
    public String model;
    public String imageSize;
    public String aspectRatio;
    public boolean dryRun;
    /** RUNNING / DONE / ABORTED */
    public String state = "RUNNING";
    public List<ShotResult> items = new ArrayList<ShotResult>();
    public long startedAt = System.currentTimeMillis();
    public long totalElapsedMs;
    public double estimatedCost;
    /** 单张真实单价（来自公开价格目录，读取失败时回退配置兜底价） */
    public double unitPrice;
    /** 单价来源说明，供页面展示 */
    public String priceNote = "";
    public int successCount;
    public int degradedCount;
    public int placeholderCount;
    public int failedCount;
    public String abortReason;

    public ShotResult find(String shotId) {
        for (ShotResult r : items) {
            if (shotId != null && shotId.equals(r.shotId)) return r;
        }
        return null;
    }

    public void recompute() {
        successCount = 0;
        degradedCount = 0;
        placeholderCount = 0;
        failedCount = 0;
        for (ShotResult r : items) {
            if ("SUCCESS".equals(r.status)) {
                successCount++;
                if (r.attempts > 1 || r.usedReference) degradedCount++;
            } else if ("DEGRADED".equals(r.status)) {
                successCount++;
                degradedCount++;
            } else if ("PLACEHOLDER".equals(r.status)) {
                placeholderCount++;
            } else if ("FAILED".equals(r.status) || "TIMEOUT_PENDING".equals(r.status)) {
                failedCount++;
            }
        }
        totalElapsedMs = System.currentTimeMillis() - startedAt;
    }

    public boolean finished() {
        for (ShotResult r : items) {
            if ("PENDING".equals(r.status) || "RUNNING".equals(r.status)) return false;
        }
        return true;
    }

    /**
     * 收尾：全部单张都结束后把批次置为 DONE。
     * 这是唯一置完成态的入口，成功路径也必须走到这里，否则前端永远等不到 DONE。
     * ABORTED 表示主动熔断，保留原语义不被覆盖。
     */
    public boolean finishIfDone() {
        if (finished() && !"ABORTED".equals(state)) {
            state = "DONE";
            return true;
        }
        return false;
    }
}
