package com.ouzan.ozontest.core.log;

import com.ouzan.ozontest.core.AppConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Service;

import java.io.BufferedWriter;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDate;

/**
 * 唯一写日志文件的地方。
 *
 * 设计要点：
 *  - 按天单文件：app-yyyy-MM-dd.log，每次写入前校验日期，跨零点自动切新文件
 *  - 线程安全：整条事件在锁外拼好，锁内只做 IO；每条 flush，崩溃最多丢一条
 *  - 永不抛异常：日志写失败只在控制台提示一次，绝不影响接口返回
 *  - 不依赖 SLF4J/Logback，避免与 Spring 自身日志混在一起
 */
@Service
public class LogService implements ApplicationRunner {

    private static final Object LOCK = new Object();

    private final AppConfig config;
    private final Clock clock;

    private BufferedWriter writer;
    private LocalDate openedDay;
    private boolean warned;

    @Autowired
    public LogService(AppConfig config) {
        this(config, Clock.systemDefaultZone());
    }

    /** 供测试注入固定时钟，验证跨天切文件 */
    LogService(AppConfig config, Clock clock) {
        this.config = config;
        this.clock = clock;
    }

    public String dir() {
        return config.getLogDir();
    }

    public File currentFile() {
        return new File(config.getLogDir(), "app-" + LocalDate.now(clock) + ".log");
    }

    /** 追加一条事件 */
    public void write(LogEvent e) {
        if (e == null) return;
        String record = e.render(config.getLogMaxBlockBytes());
        synchronized (LOCK) {
            try {
                BufferedWriter w = writerFor(LocalDate.now(clock));
                w.write(record);
                w.flush();
                if (warned) {
                    warned = false;
                    System.out.println("[日志] 写入已恢复：" + currentFile().getAbsolutePath());
                }
            } catch (Exception ex) {
                if (!warned) {
                    warned = true;
                    System.out.println("[日志] 写入失败（不影响业务）：" + dir() + " → " + ex);
                }
            }
        }
    }

    private BufferedWriter writerFor(LocalDate day) throws Exception {
        if (writer != null && day.equals(openedDay)) {
            return writer;
        }
        if (writer != null) {
            try {
                writer.close();
            } catch (Exception ignored) {
            }
        }
        File d = new File(config.getLogDir());
        if (!d.exists() && !d.mkdirs()) {
            throw new IllegalStateException("无法创建日志目录：" + d.getAbsolutePath());
        }
        File f = new File(d, "app-" + day + ".log");
        writer = Files.newBufferedWriter(f.toPath(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        openedDay = day;
        System.out.println("[日志] 当前文件：" + f.getAbsolutePath());
        return writer;
    }

    /** 启动横幅 + 一条 session.start，排查前先看这条确认「哪次运行、什么配置」 */
    @Override
    public void run(ApplicationArguments args) {
        File f = currentFile();
        System.out.println("========================================================");
        System.out.println("[日志] 目录    : " + dir());
        System.out.println("[日志] 当日文件: " + f.getName());
        System.out.println("[日志] 单块上限: " + config.getLogMaxBlockKb() + " KB   正文记录: "
                + (config.isLogBody() ? "ON" : "OFF"));
        System.out.println("[日志] 输出目录: " + config.getOutputDir());
        System.out.println("========================================================");

        write(LogEvent.of(LogSteps.SYS, "session.start", "INFO", 0)
                .f("sys.pid", pid())
                .f("sys.java", System.getProperty("java.version"))
                .f("sys.os", System.getProperty("os.name") + " " + System.getProperty("os.arch"))
                .f("sys.userDir", System.getProperty("user.dir"))
                .f("cfg.logDir", dir())
                .f("cfg.outputDir", config.getOutputDir())
                .f("cfg.reasoningModel", config.getReasoningModel())
                .f("cfg.imageModel", config.getImageModel() + " / " + config.getImageSize()
                        + " / " + config.getImageAspectRatio())
                .f("cfg.hasReasoningKey", config.hasReasoning())
                .f("cfg.hasImageKey", config.hasImage())
                .f("cfg.imageConcurrency", config.getImageConcurrency())
                .f("cfg.logBody", config.isLogBody()));
    }

    private static String pid() {
        try {
            String n = java.lang.management.ManagementFactory.getRuntimeMXBean().getName();
            int i = n.indexOf('@');
            return i > 0 ? n.substring(0, i) : n;
        } catch (Exception e) {
            return "?";
        }
    }
}
