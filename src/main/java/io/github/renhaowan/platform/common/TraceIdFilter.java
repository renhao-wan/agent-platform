package io.github.renhaowan.platform.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 请求入口 traceId 过滤器：每个请求生成新的 traceId 写入 MDC 与响应头 {@code X-Trace-Id}，
 * 请求结束后清理 MDC（线程会被容器复用，不清会串到下个请求）。
 * <p>
 * 顺序提到最高：排在鉴权过滤器之前，401/403 的日志与响应同样能带上 traceId。
 * 不采信客户端传入的同名头——traceId 只标识平台内部这一次请求，避免被任意值污染日志。
 * 错误/超时的响应体在异步线程或全局异常处理器里生成，但响应头在进入过滤器时就已写好。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String traceId = TraceContext.newTraceId();
        TraceContext.set(traceId);
        response.setHeader(TraceContext.HEADER, traceId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            TraceContext.clear();
        }
    }
}
