package com.ouzan.ozontest.controller;

import com.ouzan.ozontest.core.AppConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web 配置：首页路由 + 生成图片的静态资源映射。
 * 目录取自 AppConfig，避免在 IDE 中运行时 user.dir 与项目根不一致导致图片 404。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Autowired
    private AppConfig config;

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/").setViewName("index");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String dir = config.getOutputDir();
        if (!dir.endsWith("/") && !dir.endsWith("\\")) {
            dir = dir + java.io.File.separator;
        }
        registry.addResourceHandler("/outputs/**")
                .addResourceLocations("file:" + dir)
                .setCachePeriod(0);
    }
}
