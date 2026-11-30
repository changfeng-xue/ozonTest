package com.ouzan.ozontest.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouzan.ozontest.core.model.ShotResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;

/**
 * 生成图片的存储：批次目录、原子写入、manifest 与幂等记录。
 * 文件名固定为 01-main.png 这类英文数字组合，避免中文/俄语文件名在不同系统上的编码问题。
 */
@Service
public class GeneratedImageStore {

    @Autowired
    private AppConfig config;

    public String newBatchId() {
        return new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
    }

    public File batchDir(String batchId) {
        File dir = new File(config.getOutputDir(), batchId);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /** 相对 URL，前端通过 /outputs/** 访问 */
    public String urlOf(String batchId, String fileName) {
        return "/outputs/" + batchId + "/" + fileName;
    }

    /**
     * 解码 base64 并原子写入。
     * @return 写入的文件，失败返回 null
     */
    public File saveBase64(String b64, String batchId, String fileName, ShotResult meta) {
        if (b64 == null || b64.trim().isEmpty()) return null;
        String data = b64.trim();
        if (data.startsWith("data:")) {
            int comma = data.indexOf(',');
            if (comma > 0) data = data.substring(comma + 1);
        }
        byte[] bytes;
        try {
            bytes = Base64.getMimeDecoder().decode(data);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (bytes.length < 5000) {
            return null;
        }
        String ext = "png";
        if (!(bytes.length > 4 && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50)) {
            if (bytes.length > 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8) {
                ext = "jpg";
            }
        }
        if (!fileName.endsWith("." + ext) && "jpg".equals(ext)) {
            fileName = fileName.replaceAll("\\.png$", ".jpg");
        }

        try {
            File dir = batchDir(batchId);
            File tmpDir = new File(dir, ".tmp");
            if (!tmpDir.exists()) tmpDir.mkdirs();
            File tmp = new File(tmpDir, fileName + ".part");
            Files.write(tmp.toPath(), bytes);

            File target = new File(dir, fileName);
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicFailed) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }

            if (meta != null) {
                meta.bytes = bytes.length;
                try {
                    BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
                    if (img != null) {
                        meta.width = img.getWidth();
                        meta.height = img.getHeight();
                    }
                } catch (Exception ignored) {
                }
                meta.filePath = target.getAbsolutePath();
                meta.url = urlOf(batchId, target.getName());
            }
            return target;
        } catch (Exception e) {
            return null;
        }
    }

    /** 下载远程图片字节并落盘（兼容返回 url 而非 b64 的情况） */
    public File saveBytes(byte[] bytes, String batchId, String fileName, ShotResult meta) {
        if (bytes == null || bytes.length < 1000) return null;
        String b64 = Base64.getEncoder().encodeToString(bytes);
        return saveBase64(b64, batchId, fileName, meta);
    }

    // ---------- 幂等记录 ----------

    public synchronized void writeIdem(String batchId, JsonObject idem) {
        try {
            File dir = batchDir(batchId);
            Files.write(new File(dir, "idem.json").toPath(),
                    JSON.PRETTY.toJson(idem).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    public synchronized JsonObject readIdem(String batchId) {
        try {
            File f = new File(batchDir(batchId), "idem.json");
            if (!f.exists()) return new JsonObject();
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return JsonParser.parseString(s).getAsJsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    public void writeManifest(String batchId, Object report) {
        try {
            File dir = batchDir(batchId);
            Path p = new File(dir, "manifest.json").toPath();
            Files.write(p, JSON.PRETTY.toJson(report).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    public void writeText(String batchId, String fileName, String content) {
        try {
            File dir = batchDir(batchId);
            Files.write(new File(dir, fileName).toPath(), content.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }
}
