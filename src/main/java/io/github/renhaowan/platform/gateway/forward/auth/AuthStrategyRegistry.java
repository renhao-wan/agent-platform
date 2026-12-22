package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 鉴权策略注册表：按来源连接凭证的策略类型选择策略并执行。
 * <p>
 * 未知类型与策略执行异常一律 fail-closed，返回失败结果而不是静默放行；
 * 重复策略类型在启动装配时直接失败，避免配置指向不确定的实现。
 */
@Slf4j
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
        this.strategies = Collections.unmodifiableMap(byType);
    }

    /** 按策略类型精确查找；空白类型返回 empty，不做默认策略回落。 */
    public Optional<AuthStrategy> find(String strategyType) {
        if (strategyType == null || strategyType.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(strategies.get(strategyType.trim().toLowerCase(Locale.ROOT)));
    }

    /** 可作为来源连接/契约拉取凭证配置的策略类型列表，供错误提示与配置校验使用。 */
    public List<String> configurableTypes() {
        return strategies.values().stream()
                .filter(AuthStrategy::supportsSourceCredential)
                .map(strategy -> strategy.type().trim().toLowerCase(Locale.ROOT))
                .sorted()
                .toList();
    }

    public AuthResult authenticate(AuthContext context) {
        String type = AuthStrategy.normalizeType(context == null ? null : context.strategyType());
        AuthStrategy strategy = strategies.get(type);
        if (strategy == null) {
            return AuthResult.failure("未注册的鉴权策略：" + type);
        }
        try {
            AuthResult result = strategy.apply(context);
            return result == null ? AuthResult.failure("鉴权策略返回空结果：" + type) : result;
        } catch (RuntimeException e) {
            // 异常详情只进平台日志（仅类名，避免把敏感值带出），对外只给通用失败
            log.warn("鉴权策略 {} 执行异常：{}", type, e.getClass().getSimpleName());
            return AuthResult.failure("鉴权策略执行失败（" + type + "）");
        }
    }

    public boolean supportsRefresh(AuthContext context) {
        String type = AuthStrategy.normalizeType(context == null ? null : context.strategyType());
        AuthStrategy strategy = strategies.get(type);
        return strategy != null && strategy.supportsRefresh();
    }

    /** 收到 401 后调用策略刷新；未知策略或异常一律 fail-closed。 */
    public AuthResult refresh(AuthContext context, AuthResult previousAuth) {
        String type = AuthStrategy.normalizeType(context == null ? null : context.strategyType());
        AuthStrategy strategy = strategies.get(type);
        if (strategy == null) {
            return AuthResult.failure("未注册的鉴权策略：" + type);
        }
        try {
            AuthResult result = strategy.refresh(context, previousAuth);
            return result == null ? AuthResult.failure("鉴权策略返回空结果：" + type) : result;
        } catch (RuntimeException e) {
            log.warn("鉴权策略 {} 刷新异常：{}", type, e.getClass().getSimpleName());
            return AuthResult.failure("鉴权策略刷新失败（" + type + "）");
        }
    }
}
