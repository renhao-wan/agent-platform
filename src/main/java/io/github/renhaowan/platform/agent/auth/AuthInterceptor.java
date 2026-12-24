package io.github.renhaowan.platform.agent.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

/**
 * 统一的认证与授权拦截器（注册在 /api/** 与 /admin/**）。
 * <p>默认拒绝：未标 {@link Anonymous} 的接口一律要求有效 Bearer JWT 并回库加载身份与权限；
 * 带 {@link RequiresPermission} 的接口校验权限码（满足任意一个即可，通配匹配）；路径以 /admin
 * 开头但未声明权限的接口直接 403（启动时另有 {@link AdminPermissionGuard} 拦截）。
 * <p>同步请求在 {@link #afterCompletion} 清理 {@link UserContext}；SSE 等异步请求
 * Spring 跳过 afterCompletion，由 {@link #afterConcurrentHandlingStarted} 清理，
 * 避免身份残留在处理首跳的容器线程上。
 */
@RequiredArgsConstructor
public class AuthInterceptor implements AsyncHandlerInterceptor {

    public static final String HEADER_AUTHORIZATION = "Authorization";
    public static final String BEARER_PREFIX = "Bearer ";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JwtService jwtService;
    private final RbacService rbacService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        if (findAnnotation(handlerMethod, Anonymous.class) != null) {
            return true;
        }

        String header = request.getHeader(HEADER_AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            unauthorized(response, "missing bearer token");
            return false;
        }
        UserPrincipal principal;
        try {
            JwtService.TokenClaims claims = jwtService.parse(header.substring(BEARER_PREFIX.length()).trim());
            principal = rbacService.loadPrincipal(claims.uid())
                    .map(loaded -> loaded.withClientId(claims.clientId()))
                    .orElse(null);
        } catch (JwtException | IllegalArgumentException e) {
            unauthorized(response, "invalid or expired token");
            return false;
        }
        if (principal == null) {
            unauthorized(response, "account disabled or removed");
            return false;
        }

        RequiresPermission required = findAnnotation(handlerMethod, RequiresPermission.class);
        if (required != null) {
            boolean allowed = Arrays.stream(required.value()).anyMatch(principal::hasPlatformPermission);
            if (!allowed) {
                forbidden(response, "权限不足：需要 " + String.join(" 或 ", required.value()) + " 权限");
                return false;
            }
        } else if (request.getRequestURI().startsWith("/admin")) {
            forbidden(response, "接口未声明权限要求");
            return false;
        }

        UserContext.set(principal);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        UserContext.clear();
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response,
                                               Object handler) {
        UserContext.clear();
    }

    private static <A extends Annotation> A findAnnotation(HandlerMethod handlerMethod, Class<A> type) {
        A onMethod = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getMethod(), type);
        return onMethod != null ? onMethod : AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(), type);
    }

    private void unauthorized(HttpServletResponse response, String message) throws IOException {
        writeError(response, HttpServletResponse.SC_UNAUTHORIZED, message);
    }

    private void forbidden(HttpServletResponse response, String message) throws IOException {
        writeError(response, HttpServletResponse.SC_FORBIDDEN, message);
    }

    private void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", status);
        body.put("message", message);
        body.put("data", null);
        response.getWriter().write(MAPPER.writeValueAsString(body));
    }
}
