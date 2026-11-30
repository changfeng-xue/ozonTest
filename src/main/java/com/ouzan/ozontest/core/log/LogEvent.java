package com.ouzan.ozontest.core.log;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * 一条日志事件：只负责拼文本，不落盘、不加锁。
 *
 * 结构：1 行头 + 1 行字段 + N 个原文块。
 * 字段用于快速 grep，原文块用于放 JSON / prompt / 堆栈这类需要保真的内容。
 */
public final class LogEvent {

    /** 单事件软上限：超出后后续块降级为 skipped 标记，避免一条日志吃掉整份文件 */
    private static final int MAX_EVENT_BYTES = 256 * 1024;
    private static final int MAX_FIELD_VALUE = 300;

    private final String step;
    private final String action;
    private String status;
    private long ms;
    private String trace = Trace.current();
    private String batchId;
    private String shotId;
    private String requestId;
    private final long time = System.currentTimeMillis();

    private final List<String> fields = new ArrayList<String>();
    private final List<Block> blocks = new ArrayList<Block>();
    /** 人类可读的一句话摘要，兼容旧日志的 detail 字段 */
    private String rawDetail;

    private static final class Block {
        String name;
        String content;
        int limitBytes;

        Block(String name, String content, int limitBytes) {
            this.name = name;
            this.content = content == null ? "" : content;
            this.limitBytes = limitBytes;
        }
    }

    private LogEvent(String step, String action, String status, long ms) {
        this.step = step == null ? "-" : step;
        this.action = action == null ? "-" : action;
        this.status = status == null ? "INFO" : status;
        this.ms = ms;
    }

    public static LogEvent of(String step, String action, String status, long ms) {
        return new LogEvent(step, action, status, ms);
    }

    public LogEvent status(String s) {
        this.status = s == null ? "INFO" : s;
        return this;
    }

    public LogEvent ms(long v) {
        this.ms = v;
        return this;
    }

    public LogEvent trace(String t) {
        if (t != null && !t.trim().isEmpty()) this.trace = t;
        return this;
    }

    public LogEvent batch(String id) {
        this.batchId = id;
        return this;
    }

    public LogEvent shot(String id) {
        this.shotId = id;
        return this;
    }

    public LogEvent req(String id) {
        this.requestId = id;
        return this;
    }

    /** 一句话摘要（兼容旧 detail 语义），放最后，便于人读 */
    public LogEvent detail(String text) {
        this.rawDetail = text;
        return this;
    }

    /** 追加一个单行字段；null 记为 ""，数字/布尔不加引号 */
    public LogEvent f(String key, Object value) {
        if (key == null) return this;
        String v;
        if (value == null) {
            v = "\"\"";
        } else if (value instanceof Number || value instanceof Boolean) {
            v = String.valueOf(value);
        } else {
            v = "\"" + LogMask.oneLine(String.valueOf(value), MAX_FIELD_VALUE) + "\"";
        }
        fields.add(key + "=" + v);
        return this;
    }

    /** 追加原文块（JSON / prompt / 正文），按 blockBytes 截断 */
    public LogEvent block(String name, String content, int blockBytes) {
        if (name == null || content == null || content.isEmpty()) return this;
        blocks.add(new Block(name, content, blockBytes));
        return this;
    }

    /** 追加堆栈块，固定 8KB 上限 */
    public LogEvent stack(Throwable t) {
        if (t == null) return this;
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        t.printStackTrace(pw);
        pw.flush();
        blocks.add(new Block("ex.stack", sw.toString(), 8 * 1024));
        return this;
    }

    public String getStep() { return step; }
    public String getAction() { return action; }
    public String getStatus() { return status; }
    public long getMs() { return ms; }
    public String getRequestId() { return requestId; }
    public String getTrace() { return trace; }

    /** 头行 */
    private String header() {
        StringBuilder sb = new StringBuilder();
        sb.append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS").format(new Date(time)));
        sb.append(" | ").append(step);
        sb.append(" | ").append(action);
        sb.append(" | ").append(status);
        sb.append(" | ").append(ms).append("ms");
        sb.append(" | trace=").append(trace == null ? "-" : trace);
        if (batchId != null) sb.append(" batch=").append(batchId);
        if (shotId != null) sb.append(" shot=").append(shotId);
        if (requestId != null) sb.append(" req=").append(requestId);
        return sb.toString();
    }

    /** 完整事件文本（含结尾换行） */
    public String render(int maxBlockBytes) {
        StringBuilder sb = new StringBuilder(512);
        sb.append(header()).append('\n');
        if (!fields.isEmpty()) {
            sb.append("  ");
            for (int i = 0; i < fields.size(); i++) {
                if (i > 0) sb.append("  ");
                sb.append(fields.get(i));
            }
            sb.append('\n');
        }
        if (rawDetail != null && !rawDetail.trim().isEmpty()) {
            sb.append("  detail=\"").append(LogMask.oneLine(rawDetail, 400)).append("\"\n");
        }
        int used = sb.length();
        for (Block b : blocks) {
            if (used > MAX_EVENT_BYTES) {
                sb.append("  --- SKIPPED ").append(b.name)
                        .append(" reason=event_size_limit ---\n");
                continue;
            }
            int limit = Math.min(b.limitBytes <= 0 ? maxBlockBytes : b.limitBytes, maxBlockBytes);
            String body = LogMask.text(b.content).replace("\r\n", "\n").replace('\r', '\n');
            int bytes = body.getBytes(StandardCharsets.UTF_8).length;
            boolean truncated = bytes > limit;
            String shown = truncated ? LogMask.cutUtf8(body, limit) : body;
            String sha1 = LogMask.sha1(body);

            sb.append("  --- BEGIN ").append(b.name)
                    .append(" bytes=").append(bytes)
                    .append(" sha1=").append(sha1)
                    .append(" truncated=").append(truncated)
                    .append(" ---\n");
            sb.append(shown);
            if (!shown.endsWith("\n")) sb.append('\n');
            if (truncated) {
                sb.append("…[TRUNCATED at ").append(limit).append('/').append(bytes)
                        .append(" bytes, full sha1=").append(sha1).append("]\n");
            }
            sb.append("  --- END ").append(b.name).append(" ---\n");
            used = sb.length();
        }
        return sb.toString();
    }

    /**
     * 进内存面板用的单行摘要（≤180 字符）。
     * 前端表格是六列，「详情」过长会把列撑变形，因此只放前几个字段。
     */
    public String memoryDetail() {
        if (rawDetail != null && !rawDetail.trim().isEmpty()) {
            String s = LogMask.text(rawDetail).replaceAll("\\s+", " ").trim();
            return s.length() > 180 ? s.substring(0, 180) + "…" : s;
        }
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (String f : fields) {
            if (shown >= 6) {
                sb.append(" …");
                break;
            }
            if (shown > 0) sb.append(' ');
            sb.append(f);
            shown++;
        }
        String s = LogMask.text(sb.toString()).replaceAll("\\s+", " ").trim();
        if (s.length() > 180) s = s.substring(0, 180) + "…";
        return s;
    }
}
