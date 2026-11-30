package com.ouzan.ozontest.core;

import com.ouzan.ozontest.core.log.LogEvent;
import com.ouzan.ozontest.core.log.LogMask;
import com.ouzan.ozontest.core.log.LogService;
import com.ouzan.ozontest.core.log.Trace;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;

/**
 * 调用日志：内存环形缓冲（前端日志面板用）+ 落盘（排查用）。
 * 所有日志在写入前做 Key 脱敏，避免凭证进入日志或截图。
 */
@Service
public class CallLogService {

    private static final int MAX = 200;
    private static final Object LOCK = new Object();

    private final LinkedList<Entry> buffer = new LinkedList<Entry>();

    @Autowired(required = false)
    private LogService fileLog;

    public static class Entry {
        public String time;
        public String step;
        public String action;
        public String status;
        public long ms;
        public String detail;
        public String requestId;

        public Entry(String step, String action, String status, long ms, String detail, String requestId) {
            this.time = new SimpleDateFormat("HH:mm:ss").format(new Date());
            this.step = step;
            this.action = action;
            this.status = status;
            this.ms = ms;
            this.detail = detail;
            this.requestId = requestId;
        }
    }

    /** 新建一条事件（自动带上当前 trace） */
    public LogEvent begin(String step, String action) {
        return LogEvent.of(step, action, "INFO", 0);
    }

    /**
     * 记录一条结构化事件：内存留摘要给页面，文件留全文给排查。
     */
    public void event(LogEvent e) {
        if (e == null) return;
        Entry mem = new Entry(e.getStep(), e.getAction(), e.getStatus(), e.getMs(),
                e.memoryDetail(), e.getRequestId());
        synchronized (LOCK) {
            buffer.addFirst(mem);
            while (buffer.size() > MAX) {
                buffer.removeLast();
            }
        }
        Trace.markLogged();
        if (fileLog != null) {
            fileLog.write(e);
        }
    }

    public void log(String step, String action, String status, long ms, String detail) {
        log(step, action, status, ms, detail, null);
    }

    public void log(String step, String action, String status, long ms, String detail, String requestId) {
        event(LogEvent.of(step, action, status, ms).detail(detail).req(requestId));
    }

    public List<Entry> recent(int n) {
        synchronized (LOCK) {
            List<Entry> out = new ArrayList<Entry>(buffer);
            return out.size() <= n ? out : out.subList(0, n);
        }
    }

    public void clear() {
        synchronized (LOCK) {
            buffer.clear();
        }
    }

    /** 追加到批次目录下的 run.log */
    public void appendToFile(File batchDir, Entry e) {
        if (batchDir == null || !batchDir.exists()) return;
        try {
            Path p = new File(batchDir, "run.log").toPath();
            String line = String.format("[%s] %-10s %-22s %-8s %6dms  %s%s%n",
                    e.time, safe(e.step), safe(e.action), safe(e.status), e.ms, safe(e.detail),
                    e.requestId == null ? "" : ("  req=" + e.requestId));
            Files.write(p, line.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception ignored) {
        }
    }

    /** 脱敏：sk-xxx、Bearer xxx、JSON 里的密钥字段一律替换 */
    public static String mask(String s) {
        return LogMask.text(s);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    public List<Entry> empty() {
        return Collections.emptyList();
    }
}
