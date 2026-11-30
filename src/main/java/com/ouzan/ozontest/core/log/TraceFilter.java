package com.ouzan.ozontest.core.log;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * 给每次请求分配 trace，并在业务侧完全没写日志时补一条兜底行。
 *
 * 兜底的价值：任何被漏掉、或压根没进业务方法的请求（参数缺失、404、静态映射之外的错误）
 * 都不会完全无痕，排查时能看出「前端确实调了，但后端没走到业务逻辑」。
 */
@Component
@Order(1)
public class TraceFilter extends OncePerRequestFilter {

    @Autowired
    private LogService logService;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) return true;
        // 静态资源与日志查询自身不记录，避免自激与刷屏
        return uri.startsWith("/css/") || uri.startsWith("/js/") || uri.startsWith("/images/")
                || uri.startsWith("/outputs/") || uri.startsWith("/api/log/recent")
                || uri.startsWith("/error") || "/favicon.ico".equals(uri);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws ServletException, IOException {
        Trace.begin();
        long t0 = System.currentTimeMillis();
        try {
            chain.doFilter(req, resp);
        } finally {
            try {
                if (!Trace.logged()) {
                    logService.write(LogEvent.of(LogSteps.SYS, "request.end",
                                    resp.getStatus() >= 500 ? "ERR" : (resp.getStatus() >= 400 ? "WARN" : "OK"),
                                    System.currentTimeMillis() - t0)
                            .f("req.method", req.getMethod())
                            .f("req.uri", req.getRequestURI())
                            .f("req.query", req.getQueryString())
                            .f("resp.status", resp.getStatus())
                            .f("note", "业务未写日志，由过滤器兜底"));
                }
            } finally {
                Trace.clear();
            }
        }
    }
}
