package com.ouzan.ozontest.core.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * 幂等键与任务编号推导。
 *
 * 官方规则：未取得领取编号时，可用
 *   request_id = "nerv-idem-" + SHA256(Idempotency-Key)
 * 查询原任务，避免超时后重复提交产生二次计费。
 */
public final class NervIdem {

    private NervIdem() {
    }

    /** 生成新的生图幂等键（每个新作品一个，提交前必须落盘保存） */
    public static String newImageKey() {
        return "image-" + UUID.randomUUID().toString();
    }

    public static String requestId(String idempotencyKey) {
        return "nerv-idem-" + sha256Hex(idempotencyKey);
    }

    public static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                String h = Integer.toHexString(b & 0xff);
                if (h.length() == 1) sb.append('0');
                sb.append(h);
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
