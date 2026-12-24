package io.github.renhaowan.platform.agent.auth.impl;

import io.github.renhaowan.platform.agent.auth.IdentityCredentials;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 平台账号身份提供方（provider=platform）：校验用户名 + 密码，验签通过后返回外部用户号 = 用户名。
 * <p>
 * 供管理脚本或外部客户端经 {@code /api/v1/auth/exchange} 以平台账号换取绑定调用方的 JWT；
 * 与 {@code /api/v1/auth/login} 共用 {@link PasswordAuthenticator}（同一套限流、校验与旧摘要升级）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocalIdentityProvider implements IdentityProvider {

    public static final String PROVIDER = "platform";

    private final PasswordAuthenticator passwordAuthenticator;

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public String displayName() {
        return "平台账号";
    }

    @Override
    public boolean supportsManualBinding() {
        return false;
    }

    @Override
    public String manualBindingDisabledReason() {
        return "平台账号随平台用户自动创建，无需手工绑定或解绑";
    }

    @Override
    public String externalIdHint() {
        return "平台账号由平台用户名自动生成，无需手工填写";
    }

    @Override
    public List<String> identitiesForNewPlatformUser(String username) {
        if (username == null || username.isBlank()) {
            return List.of();
        }
        return List.of(username.strip());
    }

    @Override
    public boolean autoProvisionedIdentity() {
        return true;
    }

    @Override
    public Optional<String> verify(IdentityCredentials credentials) {
        if (credentials == null || credentials.username() == null || credentials.username().isBlank()
                || credentials.password() == null || credentials.password().isBlank()) {
            return Optional.empty();
        }
        PasswordAuthenticator.Result auth =
                passwordAuthenticator.authenticate(credentials.username(), credentials.password());
        if (auth.outcome() == PasswordAuthenticator.Outcome.INVALID_CREDENTIALS) {
            return Optional.empty();
        }
        // 密码已验证通过；停用状态统一交由平台认证管线加载账号时判断。
        return Optional.of(auth.user().getUsername());
    }
}
