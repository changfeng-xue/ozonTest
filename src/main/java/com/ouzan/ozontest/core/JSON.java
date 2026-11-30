package com.ouzan.ozontest.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/**
 * 统一 Gson 实例（避免到处 new，保证序列化策略一致）。
 */
public final class JSON {

    public static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .create();

    public static final Gson PRETTY = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .setPrettyPrinting()
            .create();

    private JSON() {
    }

    public static String pretty(Object o) {
        return PRETTY.toJson(o);
    }
}
