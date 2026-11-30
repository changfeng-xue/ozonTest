package com.ouzan.ozontest.core;

import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 内置示例商品数据。
 *
 * 背景：1688 商品详情页有反爬（返回 punish 页面），程序无法稳定直接抓取；
 * 题目允许手动用官方插件采集。为了让演示不依赖浏览器插件，内置一份
 * 已核实事实的示例数据（格式与插件导出兼容），同时保留插件 JSON 导入。
 */
@Component
public class SampleProductData {

    public static final String SAMPLE_URL = "https://detail.1688.com/offer/704639068242.html";
    private static final String RESOURCE = "/sample/product-704639068242.json";

    private String cached;

    public String sampleJson() {
        if (cached != null) {
            return cached;
        }
        InputStream in = null;
        try {
            in = getClass().getResourceAsStream(RESOURCE);
            if (in == null) {
                return "{\"source\":\"sample\",\"error\":\"示例数据资源缺失\"}";
            }
            StringBuilder sb = new StringBuilder();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            cached = sb.toString();
            return cached;
        } catch (Exception e) {
            return "{\"source\":\"sample\",\"error\":\"" + e.getMessage() + "\"}";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    public boolean isSampleUrl(String url) {
        return url != null && url.contains("704639068242");
    }
}
