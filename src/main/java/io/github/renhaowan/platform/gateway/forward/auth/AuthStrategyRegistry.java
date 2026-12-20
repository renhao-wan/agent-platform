package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 鉴权策略注册表：按来源配置的鉴权类型选择策略并执行。
 * <p>
 * 未知类型与策略执行异常一律 fail-closed，返回失败结果而不是静默放行；
 * 重复策略类型在启动装配时直接失败，避免配置指向不确定的实现。
 */
@Component
public class AuthStrategyRegistry {

    private final Map<String, AuthStrategy> strategies;

    public AuthStrategyRegistry(List<AuthStrategy> strategies) {
        Map<String, AuthStrategy> byType = new LinkedHashMap<>();
        if (strategies != null) {
            for (AuthStrategy strategy : strategies) {
                if (strategy == null) {
                    continue;
                }
                if (strategy.type() == null || strategy.type().isBlank()) {
                    throw new IllegalStateException(
                            "鉴权策略类型不能为空：" + strategy.getClass().getName());
                }
                String type = AuthStrategy.normalizeType(strategy.type());
                if (byType.putIfAbsent(type, strategy) != null) {
                    throw new IllegalStateException("鉴权策略类型重复：" + type);
                }
            }
        }
        this.strategies = Map.copyOf(byType);
    }

    public AuthResult authenticate(AuthContext context) {
        String type = AuthStrategy.normalizeType(context == null ? null : context.authType());
        AuthStrategy strategy = strategies.get(type);
        if (strategy == null) {
            return AuthResult.failure("未注册的鉴权策略：" + type);
        }
        try {
            AuthResult result = strategy.apply(context);
            return result == null ? AuthResult.failure("鉴权策略返回空结果：" + type) : result;
        } catch (RuntimeException e) {
            String detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return AuthResult.failure("鉴权策略执行失败（" + type + "）：" + detail);
        }
    }
}
