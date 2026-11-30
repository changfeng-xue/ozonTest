package com.ouzan.ozontest.core.model;

/**
 * 单张图的生成结果。
 */
public class ShotResult {

    public String shotId;
    public String type;
    /** PENDING / RUNNING / SUCCESS / DEGRADED / PLACEHOLDER / FAILED / SKIPPED / TIMEOUT_PENDING */
    public String status = "PENDING";
    /** 相对 outputs 的访问路径，如 /outputs/{batchId}/01-main.png */
    public String url;
    public String filePath;
    public long elapsedMs;
    public int attempts;
    public boolean usedReference;
    /** L1 / L2 / L3 */
    public String level;
    public String idempotencyKey;
    /** 客户端按 SHA256 规则推导的恢复编号（nerv-idem-...） */
    public String requestId;
    /** 服务端领取编号 */
    public String receiptId;
    /** 服务端 X-Request-Id，排障时提供给客服定位日志（文档要求保留） */
    public String serverRequestId;
    /** 服务端下发的 poll_url / X-Nerv-Image-Poll-Url，有则优先用它领取结果 */
    public String pollUrl;
    /** 服务端 X-Should-Retry；false 表示不要重发，仅查询 */
    public String shouldRetry;
    public String failureKind;
    public String errorMessage;
    public int width;
    public int height;
    public long bytes;
    public String note;

    public ShotResult() {
    }

    public ShotResult(String shotId, String type) {
        this.shotId = shotId;
        this.type = type;
    }
}
