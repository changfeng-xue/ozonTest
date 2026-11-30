package com.ouzan.ozontest.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouzan.ozontest.core.api.HttpResult;
import com.ouzan.ozontest.core.api.NervGateClient;
import com.ouzan.ozontest.core.api.NervIdem;
import com.ouzan.ozontest.core.llm.PromptLibrary;
import com.ouzan.ozontest.core.log.LogEvent;
import com.ouzan.ozontest.core.log.LogSteps;
import com.ouzan.ozontest.core.model.GenerationReport;
import com.ouzan.ozontest.core.model.ImageShotPlan;
import com.ouzan.ozontest.core.model.ProductFacts;
import com.ouzan.ozontest.core.model.RussianCopy;
import com.ouzan.ozontest.core.model.ShotResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.annotation.PreDestroy;
import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 生图服务（真实调用 NervGate）。
 *
 * 关键设计：
 *  1. 幂等键在提交前落盘，任何重试都复用同一个键，绝不为重试生成新键（防重复计费）
 *  2. 超时/5xx 只查询原任务，不重新 POST
 *  3. 降级链 L1 参考图 → L2 纯文生图 → L3 本地占位图，每次降级都记录 attempts 与原因
 *  4. 鉴权/额度/端点类错误第一张即熔断，其余标 SKIPPED，避免浪费调用
 */
@Service
public class ImageGenService {

    @Autowired
    private AppConfig config;

    @Autowired
    private NervGateClient client;

    @Autowired
    private GeneratedImageStore store;

    @Autowired
    private CallLogService logs;

    @Autowired
    private CatalogService catalog;

    private final Map<String, GenerationReport> reports = new ConcurrentHashMap<String, GenerationReport>();
    private ExecutorService pool;

    /** 轮询降噪：同一个 requestId 的同一种状态只记一次 */
    private final java.util.Set<String> pollLogged =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    /** 批次汇总只写一次 */
    private final java.util.Set<String> summarized =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    @PreDestroy
    public void shutdown() {
        if (pool != null) pool.shutdownNow();
    }

    private synchronized ExecutorService pool() {
        if (pool == null) {
            pool = Executors.newFixedThreadPool(config.getImageConcurrency());
        }
        return pool;
    }

    public GenerationReport report(String batchId) {
        return reports.get(batchId);
    }

    public boolean isRunning(String batchId) {
        GenerationReport r = reports.get(batchId);
        return r != null && "RUNNING".equals(r.state);
    }

    /**
     * 启动一批生成（异步）。
     */
    public GenerationReport start(String batchId, ImageShotPlan plan, ProductFacts facts,
                                  RussianCopy copy, boolean dryRun) {
        GenerationReport report = new GenerationReport();
        report.batchId = batchId;
        report.model = config.getImageModel();
        report.imageSize = config.getImageSize();
        report.aspectRatio = config.getImageAspectRatio();
        report.dryRun = dryRun;

        boolean useRef = config.isImageWithReference() && facts != null
                && facts.imageUrls != null && !facts.imageUrls.isEmpty();

        for (ImageShotPlan.Shot shot : plan.shots) {
            ShotResult sr = new ShotResult(shot.shotId, shot.type);
            sr.status = dryRun ? "DRY" : "PENDING";
            report.items.add(sr);
        }
        // 成本估算改为读取实时公开价格目录；目录不可用时回退配置兜底价
        if (dryRun) {
            report.estimatedCost = 0;
            report.unitPrice = 0;
            report.priceNote = "dryRun，未调用接口，零费用";
        } else {
            CatalogService.Quote quote = catalog.quoteConfigured();
            report.unitPrice = quote.unitPrice;
            report.priceNote = quote.describe() + (quote.note.isEmpty() ? "" : "；" + quote.note);
            report.estimatedCost = plan.shots.size() * quote.unitPrice;
        }
        reports.put(batchId, report);
        if (!dryRun) {
            beginBatch(batchId);
        }

        if (dryRun) {
            StringBuilder sb = new StringBuilder();
            sb.append("# 生图 Prompt 预览（dryRun，未调用 API，零费用）\n");
            sb.append("# batch=").append(batchId)
                    .append(" model=").append(config.getImageModel())
                    .append(" size=").append(config.getImageSize())
                    .append(" ratio=").append(config.getImageAspectRatio()).append("\n\n");
            for (ImageShotPlan.Shot shot : plan.shots) {
                String prompt = PromptLibrary.buildImagePrompt(shot, facts, plan, useRef);
                sb.append("## ").append(shot.shotId).append(" ").append(shot.type)
                        .append("　参考图=").append(useRef ? "是" : "否").append("\n");
                sb.append(prompt).append("\n\n");
                ShotResult sr = report.find(shot.shotId);
                if (sr != null) {
                    sr.note = "dryRun：仅生成 prompt";
                    sr.level = "DRY";
                }
                logs.log("生图", "dryRun " + shot.shotId, "OK", 0, shot.type);
            }
            store.writeText(batchId, "prompts.txt", sb.toString());
            store.writeManifest(batchId, report);
            report.state = "DONE";
            report.recompute();
            return report;
        }

        final boolean ref = useRef;
        for (final ImageShotPlan.Shot shot : plan.shots) {
            pool().submit(new Runnable() {
                @Override
                public void run() {
                    processShot(report, shot, plan, facts, copy, ref);
                }
            });
        }
        return report;
    }

    /**
     * 继续查询：只对已完成提交但结果未取回的任务做 GET 查询，绝不重新 POST。
     */
    public GenerationReport resume(String batchId) {
        GenerationReport report = reports.get(batchId);
        if (report == null) return null;
        for (ShotResult sr : report.items) {
            boolean need = "TIMEOUT_PENDING".equals(sr.status)
                    || ("PLACEHOLDER".equals(sr.status) && sr.requestId != null
                        && (sr.failureKind == null || sr.failureKind.startsWith("SERVER_")
                            || "TIMEOUT".equals(sr.failureKind) || "TASK_FAILED".equals(sr.failureKind)));
            if (!need || sr.requestId == null) continue;

            Parsed p = queryOnce(sr.requestId, sr.receiptId, sr.pollUrl);
            if (p.b64 != null) {
                String fileName = sr.shotId + "-" + sr.type + ".png";
                File f = store.saveBase64(p.b64, batchId, fileName, sr);
                if (f != null) {
                    synchronized (sr) {
                        sr.status = "SUCCESS";
                        sr.level = "L2-resume";
                        sr.failureKind = null;
                        sr.errorMessage = null;
                        sr.note = "通过继续查询取回结果（未重新提交）";
                    }
                    logs.log("生图", "继续查询 " + sr.shotId, "OK", 0, "取回结果", sr.requestId);
                }
            } else if (p.failed) {
                synchronized (sr) {
                    sr.status = "FAILED";
                    sr.errorMessage = p.message;
                }
            }
        }
        synchronized (report) {
            report.recompute();
            report.finishIfDone();
        }
        store.writeManifest(batchId, report);
        summarizeIfDone(report);
        return report;
    }

    // ---------- 单张处理 ----------
    private void processShot(GenerationReport report, ImageShotPlan.Shot shot, ImageShotPlan plan,
                             ProductFacts facts, RussianCopy copy, boolean useRef) {
        long start = System.currentTimeMillis();
        ShotResult sr = report.find(shot.shotId);
        if (sr == null) return;

        synchronized (sr) {
            sr.status = "RUNNING";
        }

        // 熔断：无 Key 直接占位
        if (!config.hasImage()) {
            placeholder(report, shot, sr, "NO_KEY", "未配置 IMAGE_API_KEY");
            return;
        }
        if ("ABORTED".equals(report.state)) {
            synchronized (sr) {
                sr.status = "SKIPPED";
                sr.note = "批次已熔断：" + report.abortReason;
            }
            return;
        }

        String prompt = PromptLibrary.buildImagePrompt(shot, facts, plan, useRef);
        // L1：带参考图。参考图优先转成 data URL，避免服务端抓不到第三方图床（防盗链/UA 限制）
        boolean attemptRef = useRef && shot.needReferenceImage;
        String refPayload = null;
        if (attemptRef) {
            refPayload = resolveReference(facts.imageUrls.get(0));
            if (refPayload == null) {
                attemptRef = false;
                logs.log("生图", "参考图预检 " + shot.shotId, "WARN", 0, "参考图不可下载，跳过参考图");
            } else {
                logs.log("生图", "参考图就绪 " + shot.shotId, "OK", 0,
                        refPayload.startsWith("data:") ? "已转为内联 base64（含正确 MIME）" : "使用 https 直链");
            }
        }

        Outcome out = submitAndWait(sr, shot, prompt, refPayload);

        // 只有鉴权/额度/端点/未配 Key 属于熔断类；503 等可恢复失败不再整批中止
        if (out.b64 == null && isAbortKind(out.fatalKind)) {
            synchronized (report) {
                if (!"ABORTED".equals(report.state)) {
                    report.state = "ABORTED";
                    report.abortReason = out.fatalKind + ": " + out.message;
                }
            }
            placeholder(report, shot, sr, out.fatalKind, out.message);
            return;
        }

        if (out.b64 == null && attemptRef) {
            // L2：降级为纯文生图（参考图失败不再拖垮整批）
            logs.log("生图", "降级 L2 " + shot.shotId, "WARN",
                    System.currentTimeMillis() - start, "参考图模式失败：" + out.message);
            synchronized (sr) {
                sr.attempts++;
                sr.note = "参考图失败已降级为纯文生图（" + nvl(out.fatalKind, "FAILED") + "）";
            }
            String prompt2 = PromptLibrary.buildImagePrompt(shot, facts, plan, false);
            Outcome out2 = submitAndWait(sr, shot, prompt2, null);
            if (out2.b64 != null) {
                finishSuccess(report, shot, sr, out2, System.currentTimeMillis() - start, "L2");
                return;
            }
            if (isAbortKind(out2.fatalKind)) {
                synchronized (report) {
                    if (!"ABORTED".equals(report.state)) {
                        report.state = "ABORTED";
                        report.abortReason = out2.fatalKind + ": " + out2.message;
                    }
                }
            }
            placeholder(report, shot, sr, out2.fatalKind == null ? "FAILED" : out2.fatalKind, out2.message);
            return;
        }

        if (out.b64 != null) {
            finishSuccess(report, shot, sr, out, System.currentTimeMillis() - start, attemptRef ? "L1" : "L2");
            return;
        }

        placeholder(report, shot, sr, out.fatalKind == null ? "FAILED" : out.fatalKind, out.message);
    }

    private void finishSuccess(GenerationReport report, ImageShotPlan.Shot shot, ShotResult sr,
                               Outcome out, long elapsed, String level) {
        File f = store.saveBase64(out.b64, report.batchId, shot.fileName(), sr);
        if (f == null) {
            placeholder(report, shot, sr, "DECODE_FAILED", "返回内容无法解码为有效图片");
            return;
        }
        synchronized (sr) {
            sr.status = "SUCCESS";
            sr.level = level;
            sr.elapsedMs = elapsed;
            sr.usedReference = "L1".equals(level);
            sr.failureKind = null;
            sr.errorMessage = null;
            if (sr.note == null) sr.note = "L1".equals(level) ? "参考图生图成功" : "文生图成功";
        }
        logs.log("生图", "生成 " + shot.shotId + " " + shot.type, "OK", elapsed,
                level + " " + sr.width + "x" + sr.height + " " + sr.bytes + "B", sr.requestId);
        synchronized (report) {
            report.recompute();
            report.finishIfDone();
            store.writeManifest(report.batchId, report);
        }
        summarizeIfDone(report);
    }

    private void placeholder(GenerationReport report, ImageShotPlan.Shot shot, ShotResult sr,
                             String kind, String message) {
        try {
            File dir = store.batchDir(report.batchId);
            File out = new File(dir, shot.fileName());
            drawPlaceholder(out, shot, report.batchId);
            synchronized (sr) {
                sr.status = "PLACEHOLDER";
                sr.level = "L3";
                sr.failureKind = kind;
                sr.errorMessage = message;
                sr.filePath = out.getAbsolutePath();
                sr.url = store.urlOf(report.batchId, out.getName());
                sr.bytes = out.length();
                if (sr.note == null) sr.note = "API 失败，使用本地占位图";
            }
            logs.log("生图", "占位 " + shot.shotId, "WARN", 0, kind + " " + message);
        } catch (Exception e) {
            synchronized (sr) {
                sr.status = "FAILED";
                sr.failureKind = kind;
                sr.errorMessage = message + "；占位图也失败：" + e.getMessage();
            }
        }
        synchronized (report) {
            report.recompute();
            report.finishIfDone();
            store.writeManifest(report.batchId, report);
        }
        summarizeIfDone(report);
    }

    // ---------- 提交与轮询 ----------

    private static class Outcome {
        String b64;
        String fatalKind;
        String message;
    }

    private Outcome submitAndWait(ShotResult sr, ImageShotPlan.Shot shot, String prompt, String referenceUrl) {
        Outcome out = new Outcome();

        String idemKey = NervIdem.newImageKey();
        String requestId = NervIdem.requestId(idemKey);
        synchronized (sr) {
            sr.idempotencyKey = idemKey;
            sr.requestId = requestId;
            sr.attempts++;
        }
        persistIdem(sr);

        JsonObject body = new JsonObject();
        body.addProperty("model", config.getImageModel());
        body.addProperty("prompt", prompt);
        body.addProperty("image_size", config.getImageSize());
        body.addProperty("aspect_ratio", config.getImageAspectRatio());
        body.addProperty("n", 1);
        body.addProperty("response_format", "b64_json");
        if (referenceUrl != null) {
            JsonArray arr = new JsonArray();
            arr.add(referenceUrl);
            body.add("image", arr);
        }

        long t0 = System.currentTimeMillis();
        HttpResult r = client.submitImage(body.toString(), idemKey, 150);
        captureHeaders(sr, r);
        LogEvent submitEv = logs.begin(LogSteps.IMAGE, "shot.submit")
                .status(r.hasTransportError() ? "ERR" : String.valueOf(r.getStatus()))
                .ms(System.currentTimeMillis() - t0)
                .batch(currentBatch)
                .shot(shot.shotId)
                .req(requestId)
                .f("shot.id", shot.shotId)
                .f("shot.type", shot.type)
                .f("shot.attempt", sr.attempts)
                .f("shot.withReference", referenceUrl != null)
                .f("shot.prompt.bytes", prompt == null ? 0 : prompt.length())
                .f("cfg.model", config.getImageModel())
                .f("cfg.size", config.getImageSize() + " / " + config.getImageAspectRatio())
                .f("resp.xRequestId", sr.serverRequestId)
                .f("resp.xShouldRetry", sr.shouldRetry)
                .f("resp.error", r.hasTransportError() ? r.getErrorMessage() : "")
                .detail((referenceUrl != null ? "[参考图] " : "[文生图] ") + shot.type);
        if (config.isLogBody() && prompt != null) {
            submitEv.block("shot." + shot.shotId + ".prompt", prompt, config.getLogMaxBlockBytes());
        }
        logs.event(submitEv);

        // 传输层超时：只查询，不重发
        if (r.hasTransportError()) {
            if (r.isTimeout()) {
                Parsed p = waitForResult(requestId, null, null, config.getImageTaskTimeoutSec());
                if (p.b64 != null) {
                    out.b64 = p.b64;
                    return out;
                }
                out.fatalKind = "TIMEOUT";
                out.message = "提交超时，已按幂等键查询原任务仍未取得结果（未重新提交以免二次计费）";
                return out;
            }
            out.fatalKind = "NETWORK";
            out.message = r.getErrorMessage();
            return out;
        }

        // 鉴权 / 额度 / 端点错误 → 熔断
        if (r.getStatus() == 401 || r.getStatus() == 403) {
            out.fatalKind = "AUTH";
            out.message = NervGateClient.errorMessage(r);
            return out;
        }
        if (r.getStatus() == 402) {
            out.fatalKind = "QUOTA";
            out.message = NervGateClient.errorMessage(r);
            return out;
        }
        if (r.getStatus() == 404) {
            out.fatalKind = "ENDPOINT";
            out.message = "接口路径不存在，请核对 IMAGE_BASE_URL：" + NervGateClient.errorMessage(r);
            return out;
        }
        if (r.getStatus() == 429) {
            sleep(parseRetryAfter(r, 15));
            Parsed p = waitForResult(requestId, null, null, 120);
            if (p.b64 != null) {
                out.b64 = p.b64;
                return out;
            }
            out.fatalKind = "RATE_LIMIT";
            out.message = NervGateClient.errorMessage(r);
            return out;
        }

        Parsed p = parseImageResponse(r);
        p.pollUrl = parsePollUrl(r, p.pollUrl);
        if (p.receiptId != null || p.pollUrl != null) {
            synchronized (sr) {
                if (p.receiptId != null) sr.receiptId = p.receiptId;
                if (p.pollUrl != null) sr.pollUrl = p.pollUrl;
            }
            persistIdem(sr);
        }
        if (p.b64 != null) {
            out.b64 = p.b64;
            return out;
        }
        if (p.pending || r.getStatus() == 202) {
            Parsed done = waitForResult(requestId, p.receiptId, p.pollUrl, config.getImageTaskTimeoutSec());
            if (done.b64 != null) {
                out.b64 = done.b64;
                return out;
            }
            out.fatalKind = done.failed ? "TASK_FAILED" : "TIMEOUT_PENDING";
            out.message = done.failed ? done.message : "任务处理中，超过等待时间，可点击「继续查询」";
            return out;
        }
        // 5xx（503 最常见）：按文档先查询原任务，不自动重发，也不熔断整批
        if (r.getStatus() >= 500) {
            Parsed q = queryOnce(requestId, p.receiptId, p.pollUrl);
            if (q.b64 != null) {
                out.b64 = q.b64;
                return out;
            }
            if (q.failed) {
                out.fatalKind = "TASK_FAILED";
                out.message = q.message;
                return out;
            }
            out.fatalKind = "SERVER_" + r.getStatus();
            out.message = "服务端 " + r.getStatus() + "（X-Should-Retry=" + nvl(sr.shouldRetry, "未提供")
                    + "），已按幂等键查询原任务仍未取得结果；未自动重发以免二次计费。原始信息："
                    + NervGateClient.errorMessage(r);
            return out;
        }
        if (p.failed) {
            out.fatalKind = "TASK_FAILED";
            out.message = p.message;
            return out;
        }
        if (!r.is2xx()) {
            out.fatalKind = "HTTP_" + r.getStatus();
            out.message = NervGateClient.errorMessage(r);
            return out;
        }
        out.fatalKind = "EMPTY_RESULT";
        out.message = "接口返回 200 但未包含图片数据：" + r.brief();
        return out;
    }

    private static class Parsed {
        String b64;
        String receiptId;
        /** 服务端下发的领取地址（poll_url 字段或 X-Nerv-Image-Poll-Url 头） */
        String pollUrl;
        boolean pending;
        boolean failed;
        String message;
    }

    private Parsed parseImageResponse(HttpResult r) {
        Parsed p = new Parsed();
        if (r == null || r.getBody() == null) return p;
        try {
            JsonObject root = JsonParser.parseString(r.getBody()).getAsJsonObject();
            String status = optString(root, "status");
            if (status != null) {
                String s = status.toLowerCase();
                if ("failed".equals(s) || "error".equals(s)) p.failed = true;
                else if ("processing".equals(s) || "queued".equals(s) || "pending".equals(s) || "running".equals(s)) p.pending = true;
            }
            String receipt = optString(root, "receipt_id");
            if (receipt == null) receipt = optString(root, "receiptId");
            if (receipt == null && r.header("X-Nerv-Image-Receipt") != null) {
                receipt = r.header("X-Nerv-Image-Receipt");
            }
            p.receiptId = receipt;

            String poll = optString(root, "poll_url");
            if (poll == null) poll = optString(root, "pollUrl");
            if (poll == null) poll = r.header("X-Nerv-Image-Poll-Url");
            p.pollUrl = poll;

            JsonArray data = root.getAsJsonArray("data");
            if (data != null && data.size() > 0) {
                JsonElement el = data.get(0);
                if (el.isJsonObject()) {
                    JsonObject o = el.getAsJsonObject();
                    String b = optString(o, "b64_json");
                    if (b == null) b = optString(o, "b64");
                    if (b == null) b = optString(o, "image_base64");
                    p.b64 = b;
                    String st = optString(o, "status");
                    if (st != null) {
                        if ("failed".equalsIgnoreCase(st)) p.failed = true;
                        else if (!"success".equalsIgnoreCase(st)) p.pending = true;
                    }
                    if (o.has("url") && p.b64 == null) {
                        p.message = "响应为图片 URL（未使用 b64）：" + optString(o, "url");
                    }
                } else if (el.isJsonPrimitive()) {
                    p.b64 = el.getAsString();
                }
            }
            if (root.has("error")) {
                p.failed = true;
                p.message = NervGateClient.errorMessage(r);
            }
            if (root.has("billing_status") && "released".equalsIgnoreCase(optString(root, "billing_status"))) {
                p.failed = true;
                if (p.message == null) p.message = "任务失败且预占已释放";
            }
        } catch (Exception ignored) {
        }
        return p;
    }

    /** 单次查询：优先 poll_url，其次 requests，404 再查 receipt。用于 5xx 后确认原任务状态 */
    private Parsed queryOnce(String requestId, String receiptId, String pollUrl) {
        if (pollUrl != null && !pollUrl.trim().isEmpty()) {
            HttpResult qp = client.queryPollUrl(pollUrl);
            if (qp != null && !qp.hasTransportError() && qp.getStatus() != 404) {
                Parsed pp = parseImageResponse(qp);
                pp.pollUrl = parsePollUrl(qp, pollUrl);
                if (pp.b64 != null || pp.failed || pp.pending) return pp;
            }
        }
        if (requestId != null) {
            HttpResult q = client.queryRequest(requestId);
            Parsed p = parseImageResponse(q);
            if (p.b64 != null || p.failed) return p;
            if (q.getStatus() == 404 && receiptId != null) {
                Parsed p2 = parseImageResponse(client.queryReceipt(receiptId));
                if (p2.b64 != null || p2.failed) return p2;
                return p2;
            }
            return p;
        }
        return new Parsed();
    }

    /** 轮询原任务：先查 poll_url / requests，404 再查 receipt；绝不重新 POST */
    private Parsed waitForResult(String requestId, String receiptId, String pollUrl, int timeoutSec) {
        long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
        int[] waits = {10, 10, 15, 20, 30, 30, 30, 30, 30, 30};
        int i = 0;
        while (System.currentTimeMillis() < deadline) {
            sleep(waits[Math.min(i, waits.length - 1)]);
            i++;
            Parsed p = queryOnce(requestId, receiptId, pollUrl);
            if (p.b64 != null) return p;
            if (p.failed) return p;
            // 同一次请求的「处理中」只记第一条，避免每 10 秒刷一条
            String pollKey = requestId + "|" + (p.pending ? "PENDING" : "UNKNOWN");
            if (pollLogged.add(pollKey)) {
                logs.event(logs.begin(LogSteps.IMAGE, "shot.poll")
                        .status("POLL").batch(currentBatch).req(requestId)
                        .f("poll.requestId", requestId)
                        .f("poll.state", p.pending ? "处理中" : "未知状态")
                        .f("poll.pollUrl", pollUrl)
                        .detail(p.pending ? "原任务处理中（后续轮询不再重复记录）" : "轮询返回未知状态"));
            }
        }
        Parsed timeout = new Parsed();
        timeout.pending = true;
        return timeout;
    }

    /** 服务端下发的领取地址：poll_url 字段 或 X-Nerv-Image-Poll-Url 响应头 */
    private String parsePollUrl(HttpResult r, String fromBody) {
        if (fromBody != null && !fromBody.trim().isEmpty()) return fromBody.trim();
        if (r == null) return null;
        String h = r.header("X-Nerv-Image-Poll-Url");
        return h == null || h.trim().isEmpty() ? null : h.trim();
    }

    /** 保存排障线索：X-Request-Id（客服定位用）与 X-Should-Retry（是否允许重发） */
    private void captureHeaders(ShotResult sr, HttpResult r) {
        if (sr == null || r == null || r.hasTransportError()) return;
        String srv = r.header("X-Request-Id");
        if (srv == null) srv = r.header("X-Client-Request-Id");
        String retry = r.header("X-Should-Retry");
        synchronized (sr) {
            if (srv != null && !srv.trim().isEmpty()) sr.serverRequestId = srv.trim();
            if (retry != null && !retry.trim().isEmpty()) sr.shouldRetry = retry.trim().toLowerCase();
        }
    }

    /** 排障后缀：把服务端请求编号与重试建议带进日志 */
    private String triage(HttpResult r) {
        if (r == null || r.hasTransportError()) return "";
        StringBuilder sb = new StringBuilder();
        String srv = r.header("X-Request-Id");
        if (srv != null && !srv.trim().isEmpty()) sb.append(" | X-Request-Id=").append(srv.trim());
        String retry = r.header("X-Should-Retry");
        if (retry != null && !retry.trim().isEmpty()) sb.append(" | X-Should-Retry=").append(retry.trim());
        return sb.toString();
    }

    /** 熔断类错误：重试或降级都不会成功，直接中止整批避免浪费调用 */
    private static boolean isAbortKind(String kind) {
        return "AUTH".equals(kind) || "QUOTA".equals(kind)
                || "ENDPOINT".equals(kind) || "NO_KEY".equals(kind);
    }

    /**
     * 参考图准备。
     * 优先生成 data:image/...;base64 内联数据（含正确 MIME），避免服务端抓不到第三方图床；
     * 图片过大或无法识别格式时退回 https 直链。
     */
    private String resolveReference(String url) {
        if (url == null || url.trim().isEmpty()) return null;
        String u = url.trim();
        try {
            HttpResult r = client.download(u, 25);
            if (!r.is2xx() || r.getBytes() == null || r.getBytes().length < 2000) {
                return u.startsWith("https://") ? u : null;
            }
            byte[] b = r.getBytes();
            String mime = detectMime(b);
            if (mime == null) return u.startsWith("https://") ? u : null;
            if (b.length > 6 * 1024 * 1024) return u.startsWith("https://") ? u : null;
            return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(b);
        } catch (Exception e) {
            return u.startsWith("https://") ? u : null;
        }
    }

    /** 按文件头识别图片 MIME，不能传裸 Base64 */
    private static String detectMime(byte[] b) {
        if (b == null || b.length < 12) return null;
        if ((b[0] & 0xFF) == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47) return "image/png";
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "image/gif";
        return null;
    }

    private int parseRetryAfter(HttpResult r, int def) {
        String v = r.header("Retry-After");
        if (v != null) {
            try {
                return Math.min(60, Math.max(1, Integer.parseInt(v.trim())));
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }

    /**
     * 批次汇总只写一次：整批结果、成本、每张的最终状态都在一条事件里，便于直接粘贴复盘。
     */
    public void summarizeIfDone(GenerationReport r) {
        if (r == null) return;
        if (!"DONE".equals(r.state) && !"ABORTED".equals(r.state)) return;
        if (!summarized.add(r.batchId)) return;

        String st = "ABORTED".equals(r.state) ? "ERR"
                : ((r.placeholderCount > 0 || r.degradedCount > 0) ? "PARTIAL" : "OK");
        LogEvent ev = logs.begin(LogSteps.IMAGE, "batch.summary")
                .status(st)
                .ms(r.totalElapsedMs)
                .batch(r.batchId)
                .f("batch.state", r.state)
                .f("batch.count", r.items.size())
                .f("batch.ok", r.successCount)
                .f("batch.degraded", r.degradedCount)
                .f("batch.placeholder", r.placeholderCount)
                .f("batch.failed", r.failedCount)
                .f("batch.abortReason", r.abortReason)
                .f("cost.unitPrice", r.unitPrice)
                .f("cost.estimated", r.estimatedCost)
                .f("cost.note", r.priceNote);
        for (ShotResult s : r.items) {
            String line = s.type + "|" + s.status + "|" + nvl(s.level, "-") + "|att=" + s.attempts
                    + "|" + s.elapsedMs + "ms|" + (s.width > 0 ? s.width + "x" + s.height : "-")
                    + "|" + (s.bytes / 1024) + "KB"
                    + (s.failureKind == null ? "" : "|" + s.failureKind);
            ev.f("shot." + s.shotId, line);
            if (s.errorMessage != null) {
                ev.f("shot." + s.shotId + ".err", s.errorMessage);
            }
        }
        ev.detail("批次结束：" + r.successCount + " 成功 / " + r.placeholderCount
                + " 占位 / " + r.failedCount + " 失败，用时 " + (r.totalElapsedMs / 1000) + "s");
        logs.event(ev);
        store.writeManifest(r.batchId, r);
    }

    private void persistIdem(ShotResult sr) {
        // 幂等记录按 shotId 索引，立即落盘；重试时复用同一 key，绝不为重试换新 key
        try {
            if (sr.idempotencyKey == null) return;
            JsonObject o = new JsonObject();
            o.addProperty("idempotencyKey", sr.idempotencyKey);
            o.addProperty("requestId", sr.requestId);
            if (sr.receiptId != null) o.addProperty("receiptId", sr.receiptId);
            if (sr.pollUrl != null) o.addProperty("pollUrl", sr.pollUrl);
            if (sr.serverRequestId != null) o.addProperty("serverRequestId", sr.serverRequestId);
            if (sr.shouldRetry != null) o.addProperty("shouldRetry", sr.shouldRetry);
            o.addProperty("attempts", sr.attempts);
            synchronized (currentIdem) {
                currentIdem.add(sr.shotId, o);
                if (currentBatch != null) {
                    store.writeIdem(currentBatch, currentIdem);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private JsonObject currentIdem = new JsonObject();
    private String currentBatch;

    /** 批次开始时重置幂等记录文件 */
    public void beginBatch(String batchId) {
        currentBatch = batchId;
        currentIdem = new JsonObject();
        store.writeIdem(batchId, currentIdem);
    }

    public void flushIdem() {
        if (currentBatch != null) {
            store.writeIdem(currentBatch, currentIdem);
        }
    }

    // ---------- 占位图 ----------

    private void drawPlaceholder(File out, ImageShotPlan.Shot shot, String batchId) {
        int w = 1024, h = 1024;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setColor(new Color(0xDD, 0xDD, 0xDD));
        g.setStroke(new BasicStroke(3f));
        g.drawRect(20, 20, w - 40, h - 40);

        g.setColor(new Color(0x33, 0x33, 0x33));
        g.setFont(new Font("Microsoft YaHei", Font.BOLD, 52));
        drawCentered(g, nvl(shot.ruHeadline, shot.type), w, h / 2 - 40);

        g.setColor(new Color(0x99, 0x99, 0x99));
        g.setFont(new Font("Microsoft YaHei", Font.PLAIN, 30));
        drawCentered(g, "[" + PlanService.typeZh(shot.type) + " · 占位图]", w, h / 2 + 40);
        g.setFont(new Font("Microsoft YaHei", Font.PLAIN, 22));
        drawCentered(g, "API 调用失败，未生成真实图片", w, h / 2 + 90);
        drawCentered(g, "batch " + batchId, w, h - 60);
        g.dispose();
        try {
            ImageIO.write(img, "png", out);
        } catch (Exception ignored) {
        }
    }

    private void drawCentered(Graphics2D g, String text, int width, int y) {
        FontMetrics fm = g.getFontMetrics();
        int x = Math.max(10, (width - fm.stringWidth(text)) / 2);
        g.drawString(text, x, y);
    }

    private static void sleep(int sec) {
        try {
            Thread.sleep(sec * 1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String optString(JsonObject o, String key) {
        if (o == null) return null;
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonPrimitive()) return el.getAsString();
        return null;
    }

    private static String nvl(String v, String def) {
        return v == null || v.trim().isEmpty() ? def : v;
    }

    private final AtomicInteger counter = new AtomicInteger();

    public int nextIndex() {
        return counter.incrementAndGet();
    }
}
