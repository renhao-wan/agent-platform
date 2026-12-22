package io.github.renhaowan.platform.agent.auth;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 身份提供方注册表：统一按标识查找、列出提供方，并校验标识唯一。 */
@Component
public class IdentityProviderRegistry {

    private final Map<String, IdentityProvider> providers;

    public IdentityProviderRegistry(List<IdentityProvider> providers) {
        Map<String, IdentityProvider> map = new LinkedHashMap<>();
        for (IdentityProvider provider : providers) {
            String name = provider.provider() == null ? "" : provider.provider().strip();
            if (name.isEmpty()) {
                throw new IllegalStateException("身份提供方缺少 provider 标识");
            }
            if (map.putIfAbsent(name, provider) != null) {
                throw new IllegalStateException("身份提供方重复：" + name);
            }
        }
        this.providers = Collections.unmodifiableMap(map);
    }

    public Optional<IdentityProvider> find(String provider) {
        if (provider == null || provider.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(providers.get(provider.strip()));
    }

    public List<IdentityProvider> all() {
        return List.copyOf(providers.values());
    }
}
