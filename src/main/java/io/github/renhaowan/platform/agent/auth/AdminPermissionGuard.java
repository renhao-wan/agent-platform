package io.github.renhaowan.platform.agent.auth;

import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * 启动校验：所有 /admin 下的接口必须标注 {@link RequiresPermission}，且声明的权限码已在
 * {@link PlatformPermission} 登记。漏标或拼错直接阻止启动，而不是等线上请求才发现放行/拒绝不对。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class AdminPermissionGuard implements ApplicationRunner {

    private final RequestMappingHandlerMapping handlerMapping;

    @Override
    public void run(ApplicationArguments args) {
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : handlerMapping.getHandlerMethods().entrySet()) {
            if (patternsOf(entry.getKey()).stream().noneMatch(path -> path.startsWith("/admin"))) {
                continue;
            }
            HandlerMethod handlerMethod = entry.getValue();
            RequiresPermission required = onMethodOrType(handlerMethod);
            if (required == null || required.value().length == 0) {
                throw new IllegalStateException("管理端接口必须标注 @RequiresPermission：" + handlerMethod);
            }
            for (String code : required.value()) {
                if (PlatformPermission.of(code).isEmpty()) {
                    throw new IllegalStateException(
                            "管理端接口声明了未登记的权限码 " + code + "：" + handlerMethod);
                }
            }
        }
    }

    private static RequiresPermission onMethodOrType(HandlerMethod handlerMethod) {
        RequiresPermission onMethod = AnnotatedElementUtils.findMergedAnnotation(
                handlerMethod.getMethod(), RequiresPermission.class);
        return onMethod != null ? onMethod
                : AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(), RequiresPermission.class);
    }

    private static Set<String> patternsOf(RequestMappingInfo info) {
        if (info.getPathPatternsCondition() != null) {
            return info.getPathPatternsCondition().getPatternValues();
        }
        if (info.getPatternsCondition() != null) {
            return info.getPatternsCondition().getPatterns();
        }
        return Set.of();
    }
}
