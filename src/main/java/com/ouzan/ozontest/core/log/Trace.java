package com.ouzan.ozontest.core.log;

import java.util.concurrent.ThreadLocalRandom;

/**
 * 单次请求的追踪编号。
 * 一次 HTTP 请求内的所有业务日志共享同一个 trace，便于把「一次操作」串起来；
 * 生图异步线程拿不到 ThreadLocal，由调用方把 trace 字符串显式传进去。
 */
public final class Trace {

    private Trace() {
    }

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<String>();
    private static final ThreadLocal<Boolean> LOGGED = new ThreadLocal<Boolean>();

    public static String begin() {
        String id = String.format("%08x", ThreadLocalRandom.current().nextInt());
        CURRENT.set(id);
        LOGGED.set(Boolean.FALSE);
        return id;
    }

    public static String current() {
        String v = CURRENT.get();
        return v == null ? "-" : v;
    }

    public static void set(String id) {
        if (id != null && !"-".equals(id)) {
            CURRENT.set(id);
        }
    }

    /** 业务侧写过日志后调用，供过滤器判断是否需要补一条兜底行 */
    public static void markLogged() {
        LOGGED.set(Boolean.TRUE);
    }

    public static boolean logged() {
        return Boolean.TRUE.equals(LOGGED.get());
    }

    public static void clear() {
        CURRENT.remove();
        LOGGED.remove();
    }
}
