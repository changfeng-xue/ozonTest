package com.ouzan.ozontest.controller;

import com.ouzan.ozontest.core.CallLogService;
import com.ouzan.ozontest.core.log.LogEvent;
import com.ouzan.ozontest.core.log.LogSteps;
import com.ouzan.ozontest.core.log.Trace;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import javax.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 全局异常兜底。
 *
 * 之前没有任何处理器：未捕获异常直接变成 Spring 默认 500，页面拿不到 message、磁盘上也完全没有痕迹。
 * 现在统一：
 *  1) 记一条 ERR 事件（含类型、位置、堆栈块）
 *  2) 仍然返回 HTTP 200 + success=false，保持前端「只看 success」的既有约定
 *  3) message 里带上 trace，用户可以直接把编号报出来定位
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    @Autowired
    private CallLogService logs;

    @ExceptionHandler(Throwable.class)
    public Map<String, Object> onError(HttpServletRequest req, Throwable ex) {
        String trace = Trace.current();
        logs.event(LogEvent.of(LogSteps.SYS, "exception", "ERR", 0)
                .trace(trace)
                .f("ex.type", ex.getClass().getName())
                .f("ex.msg", ex.getMessage())
                .f("ex.from", firstAppFrame(ex))
                .f("req.method", req.getMethod())
                .f("req.uri", req.getRequestURI())
                .f("req.query", req.getQueryString())
                .f("resp.httpStatus", 200)
                .detail("未捕获异常：" + ex.getClass().getSimpleName()
                        + (ex.getMessage() == null ? "" : "：" + ex.getMessage()))
                .stack(ex));

        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("success", false);
        m.put("message", "服务器内部错误，已记录日志（trace=" + trace + "）："
                + ex.getClass().getSimpleName()
                + (ex.getMessage() == null ? "" : "：" + ex.getMessage()));
        m.put("traceId", trace);
        return m;
    }

    /** 参数类错误：属于调用方问题，记 WARN 而不是 ERR */
    @ExceptionHandler({MissingServletRequestParameterException.class,
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    public Map<String, Object> onBadRequest(HttpServletRequest req, Exception ex) {
        String trace = Trace.current();
        logs.event(LogEvent.of(LogSteps.SYS, "badRequest", "WARN", 0)
                .trace(trace)
                .f("ex.type", ex.getClass().getSimpleName())
                .f("ex.msg", ex.getMessage())
                .f("req.method", req.getMethod())
                .f("req.uri", req.getRequestURI())
                .f("req.query", req.getQueryString())
                .f("req.contentType", req.getContentType())
                .detail("请求参数不合法"));

        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("success", false);
        m.put("message", "请求参数不合法：" + ex.getMessage() + "（trace=" + trace + "）");
        m.put("traceId", trace);
        return m;
    }

    /** 取堆栈里第一个项目内的帧，直接告诉排查者「哪一行炸的」 */
    private static String firstAppFrame(Throwable ex) {
        if (ex == null) return "";
        StackTraceElement[] st = ex.getStackTrace();
        if (st == null) return "";
        for (StackTraceElement e : st) {
            String cn = e.getClassName();
            if (cn != null && cn.startsWith("com.ouzan.")) {
                return cn + "." + e.getMethodName() + ":" + e.getLineNumber();
            }
        }
        return st.length > 0 ? st[0].toString() : "";
    }
}
