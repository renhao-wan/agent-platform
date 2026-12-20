package io.github.renhaowan.platform.common;

import java.security.SecureRandom;
import java.util.HexFormat;
import org.slf4j.MDC;

/**
 * 请求级 traceId 上下文（放在 MDC 的 {@code traceId} 键下）。
 * <p>
 * 平台不做分布式链路追踪，traceId 只用于把"一个请求在平台内产生的日志、消息、SSE 事件、
 * 出站请求头"串起来。入口由 {@link TraceIdFilter} 生成，跨线程池时由调用方显式
 * {@link #set(String)} / {@link #clear()}（ThreadLocal 不跨线程）。
 */
public final class TraceContext {

    public static final String MDC_KEY = "traceId";
    /** 出站 HTTP 透传头；业务后台不认也不影响，链路只覆盖到平台出站边界。 */
    public static final String HEADER = "X-Trace-Id";

    private static final SecureRandom RANDOM = new SecureRandom();

    private TraceContext() {
    }

    /** 16 位十六进制（8 字节随机），足够在单实例日志里区分请求且日志行不至于太长。 */
    public static String newTraceId() {
        byte[] bytes = new byte[8];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static String currentTraceId() {
        return MDC.get(MDC_KEY);
    }

    public static void set(String traceId) {
        if (traceId != null && !traceId.isBlank()) {
            MDC.put(MDC_KEY, traceId);
        }
    }

    public static void clear() {
        MDC.remove(MDC_KEY);
    }
}
