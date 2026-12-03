package com.snail.platform.framework.core.web;

import cn.hutool.core.util.IdUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 每个请求一个 traceId:请求头带来就沿用,没有就生成;
 * 写入 MDC(键 traceId,与 logback 的 %X{traceId} 对齐)并回写响应头,请求结束必清 MDC。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceFilter extends OncePerRequestFilter {

    /** MDC 键,与 logback pattern 的 %X{traceId} 对齐,两处只能一起改 */
    public static final String TRACE_ID = "traceId";

    /** 跨组件传递用的请求/响应头名 */
    public static final String TRACE_HEADER = "X-Trace-Id";

    /** 可沿用的传入 traceId 形状:字母数字与连字符,8-64 位(头部不可信,不合格丢弃改用新 ID,防止伪造日志条目) */
    private static final Pattern INCOMING_TRACE_ID = Pattern.compile("[A-Za-z0-9-]{8,64}");

    /**
     * 取/生成 traceId 写入 MDC 与响应头
     *
     * @param request  当前请求
     * @param response 当前响应
     * @param chain    过滤链
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader(TRACE_HEADER);
        String traceId = incoming != null && INCOMING_TRACE_ID.matcher(incoming).matches()
                ? incoming : IdUtil.fastSimpleUUID();
        MDC.put(TRACE_ID, traceId);
        response.setHeader(TRACE_HEADER, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(TRACE_ID);
        }
    }
}
