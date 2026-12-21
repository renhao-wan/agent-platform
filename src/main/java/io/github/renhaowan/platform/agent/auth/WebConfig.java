package io.github.renhaowan.platform.agent.auth;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 拦截器装配：{@link AuthInterceptor} 覆盖 /api/** 与 /admin/**，
 * 未标 {@link Anonymous} 的接口默认要求登录；/admin 接口按 {@link RequiresPermission} 校验权限。
 */
@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final JwtService jwtService;
    private final RbacService rbacService;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AuthInterceptor(jwtService, rbacService))
                .addPathPatterns("/api/**", "/admin/**");
    }
}
