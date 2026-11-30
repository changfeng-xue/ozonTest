package com.ouzan.ozontest.core;

import io.github.cdimascio.dotenv.Dotenv;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.Arrays;
import java.util.List;

/**
 * 配置中心：从环境变量或项目根目录 .env 读取。
 * 变量命名对齐官方模板：REASONING_* 用于聊天模型，IMAGE_* 用于生图。
 * 真实 Key 严禁硬编码、严禁提交仓库。
 */
@Component
public class AppConfig {

    private final Dotenv dotenv;

    private final String reasoningBaseUrl;
    private final String reasoningApiKey;
    private final String reasoningModel;
    private final boolean reasoningVision;

    private final String imageBaseUrl;
    private final String imageApiKey;
    private final String imageModel;
    private final String imageSize;
    private final String imageAspectRatio;
    private final boolean imageWithReference;
    private final int imageConcurrency;
    private final int imageTaskTimeoutSec;

    private final String baseDir;
    private final String outputDir;

    /** 日志目录：默认项目根 logs/，不放在 outputs/ 下（后者会被 /outputs/** 静态暴露） */
    private final String logDir;
    private final int logMaxBlockKb;
    private final boolean logBody;

    public AppConfig() {
        Dotenv d = null;
        try {
            d = Dotenv.configure().directory(System.getProperty("user.dir")).ignoreIfMissing().load();
        } catch (Exception ignored) {
        }
        this.dotenv = d;

        // 聊天模型
        this.reasoningBaseUrl = env("REASONING_BASE_URL", env("LLM_ENDPOINT", "https://www.nervgate.com/v1"));
        this.reasoningApiKey = env("REASONING_API_KEY", env("API_KEY", ""));
        this.reasoningModel = env("REASONING_MODEL", "gpt-6.2-sol");
        this.reasoningVision = boolEnv("REASONING_VISION", false);

        // 生图
        this.imageBaseUrl = env("IMAGE_BASE_URL", env("IMAGE_ENDPOINT", "https://www.nervgate.com/v1"));
        this.imageApiKey = env("IMAGE_API_KEY", env("API_KEY", ""));
        this.imageModel = env("IMAGE_MODEL", "GPT-Image-2.5-Flare");
        this.imageSize = env("IMAGE_SIZE", "1K");
        this.imageAspectRatio = env("IMAGE_ASPECT_RATIO", "1:1");
        this.imageWithReference = boolEnv("IMAGE_WITH_REFERENCE", true);
        this.imageConcurrency = intEnv("IMAGE_CONCURRENCY", 2);
        this.imageTaskTimeoutSec = intEnv("IMAGE_TASK_TIMEOUT_SEC", 240);

        this.baseDir = env("APP_BASE_DIR", System.getProperty("user.dir"));
        this.outputDir = env("OUTPUT_DIR", baseDir + File.separator + "outputs");

        // 日志
        this.logDir = env("LOG_DIR", baseDir + File.separator + "logs");
        this.logMaxBlockKb = intEnv("LOG_MAX_BLOCK_KB", 64);
        this.logBody = boolEnv("LOG_BODY", true);
    }

    private String env(String key, String def) {
        String v = System.getenv(key);
        if (v != null && !v.trim().isEmpty()) {
            return v.trim();
        }
        if (dotenv != null) {
            try {
                String dv = dotenv.get(key);
                if (dv != null && !dv.trim().isEmpty()) {
                    return dv.trim();
                }
            } catch (Exception ignored) {
            }
        }
        return def;
    }

    private boolean boolEnv(String key, boolean def) {
        String v = env(key, null);
        if (v == null) return def;
        return "true".equalsIgnoreCase(v) || "1".equals(v) || "yes".equalsIgnoreCase(v);
    }

    private int intEnv(String key, int def) {
        String v = env(key, null);
        if (v == null) return def;
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** Key 掩码：只显示前 7 位与后 4 位，用于健康检查接口与日志 */
    public static String mask(String key) {
        if (key == null || key.isEmpty()) return "(未配置)";
        if (key.length() <= 12) return "****";
        return key.substring(0, 7) + "****" + key.substring(key.length() - 4);
    }

    public String getReasoningBaseUrl() { return reasoningBaseUrl; }
    public String getReasoningApiKey() { return reasoningApiKey; }
    public String getReasoningModel() { return reasoningModel; }
    public boolean isReasoningVision() { return reasoningVision; }

    public String getImageBaseUrl() { return imageBaseUrl; }
    public String getImageApiKey() { return imageApiKey; }
    public String getImageModel() { return imageModel; }
    public String getImageSize() { return imageSize; }
    public String getImageAspectRatio() { return imageAspectRatio; }
    public boolean isImageWithReference() { return imageWithReference; }
    public int getImageConcurrency() { return Math.max(1, Math.min(3, imageConcurrency)); }
    public int getImageTaskTimeoutSec() { return imageTaskTimeoutSec; }

    public String getBaseDir() { return baseDir; }
    public String getOutputDir() { return outputDir; }

    public String getLogDir() { return logDir; }
    public int getLogMaxBlockKb() { return Math.max(4, Math.min(1024, logMaxBlockKb)); }
    public int getLogMaxBlockBytes() { return getLogMaxBlockKb() * 1024; }
    public boolean isLogBody() { return logBody; }

    public boolean hasReasoning() { return reasoningApiKey != null && !reasoningApiKey.isEmpty(); }
    public boolean hasImage() { return imageApiKey != null && !imageApiKey.isEmpty(); }

    /** 单张预估成本（元），1K 档位约 0.05 */
    public double estimatedCostPerImage() {
        if (imageModel != null && imageModel.startsWith("GPT-Image-2-官渠")) return 0.20;
        return 0.05;
    }

    public List<String> diagnostics() {
        return Arrays.asList(
                "REASONING_BASE_URL = " + reasoningBaseUrl,
                "REASONING_MODEL    = " + reasoningModel,
                "REASONING_API_KEY  = " + mask(reasoningApiKey),
                "IMAGE_BASE_URL     = " + imageBaseUrl,
                "IMAGE_MODEL        = " + imageModel,
                "IMAGE_API_KEY      = " + mask(imageApiKey),
                "OUTPUT_DIR         = " + outputDir,
                "LOG_DIR            = " + logDir
        );
    }
}
