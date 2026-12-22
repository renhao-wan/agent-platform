package io.github.renhaowan.platform.gateway.forward.identity;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 出站身份策略注册表：要求三种模式在启动时全部具备，避免运行时才暴露身份模式缺口。
 */
@Component
public class OutboundIdentityStrategyRegistry {

    private final Map<OutboundIdentityMode, OutboundIdentityStrategy> strategies;

    public OutboundIdentityStrategyRegistry(List<OutboundIdentityStrategy> strategies) {
        Map<OutboundIdentityMode, OutboundIdentityStrategy> byMode = new EnumMap<>(OutboundIdentityMode.class);
        if (strategies != null) {
            for (OutboundIdentityStrategy strategy : strategies) {
                if (strategy == null) {
                    continue;
                }
                if (strategy.mode() == null) {
                    throw new IllegalStateException(
                            "出站身份策略缺少模式：" + strategy.getClass().getName());
                }
                if (byMode.putIfAbsent(strategy.mode(), strategy) != null) {
                    throw new IllegalStateException("出站身份策略重复：" + strategy.mode());
                }
            }
        }
        for (OutboundIdentityMode mode : OutboundIdentityMode.values()) {
            if (!byMode.containsKey(mode)) {
                throw new IllegalStateException("缺少出站身份策略：" + mode.value());
            }
        }
        this.strategies = Collections.unmodifiableMap(byMode);
    }

    public Optional<OutboundIdentityStrategy> find(String rawMode) {
        return OutboundIdentityMode.from(rawMode).map(strategies::get);
    }
}
