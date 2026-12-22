package io.github.renhaowan.platform.agent.auth.impl;

import io.github.renhaowan.platform.agent.auth.CallerAuthStrategy;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 调用方认证策略注册表：按认证方式查找策略，启动时校验标识唯一。 */
@Component
public class CallerAuthStrategyRegistry {

    private final Map<String, CallerAuthStrategy> strategies;

    public CallerAuthStrategyRegistry(List<CallerAuthStrategy> strategies) {
        Map<String, CallerAuthStrategy> map = new LinkedHashMap<>();
        for (CallerAuthStrategy strategy : strategies) {
            String type = strategy.authType() == null ? "" : strategy.authType().strip();
            if (type.isEmpty()) {
                throw new IllegalStateException("调用方认证策略缺少 authType");
            }
            if (map.putIfAbsent(type, strategy) != null) {
                throw new IllegalStateException("调用方认证策略重复：" + type);
            }
        }
        this.strategies = Collections.unmodifiableMap(map);
    }

    public Optional<CallerAuthStrategy> find(String authType) {
        if (authType == null || authType.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(strategies.get(authType.strip()));
    }

    public CallerAuthStrategy require(String authType) {
        return find(authType).orElseThrow(() ->
                new IllegalStateException("未注册的调用方认证策略：" + authType));
    }
}
