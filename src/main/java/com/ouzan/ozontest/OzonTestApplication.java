package com.ouzan.ozontest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 启动入口。
 * 端口默认 8080，浏览器访问 http://127.0.0.1:8080 进入首页。
 */
@SpringBootApplication
public class OzonTestApplication {

    public static void main(String[] args) {
        SpringApplication.run(OzonTestApplication.class, args);
    }
}
