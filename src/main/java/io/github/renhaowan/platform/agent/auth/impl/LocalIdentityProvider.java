package io.github.renhaowan.platform.agent.auth.impl;

import io.github.renhaowan.platform.agent.auth.ExchangeRequest;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 本地账号身份提供方：校验用户名 + 密码，验签通过后返回外部用户号 = 用户名。
 * <p>
 * 供管理脚本或外部客户端经 {@code /api/v1/auth/exchange} 以本地账号换取绑定调用方的 JWT；
 * 与 {@code /api/v1/auth/login} 共用 {@link PasswordAuthenticator}（同一套限流、校验与旧摘要升级）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocalIdentityProvider implements IdentityProvider {

    public static final String PROVIDER = "local";

    private final PasswordAuthenticator passwordAuthenticator;

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public Optional<String> verify(ExchangeRequest request) {
        if (request == null || request.username() == null || request.username().isBlank()
                || request.password() == null || request.password().isBlank()) {
            return Optional.empty();
        }
        PasswordAuthenticator.Result auth =
                passwordAuthenticator.authenticate(request.username(), request.password());
        if (auth.outcome() != PasswordAuthenticator.Outcome.SUCCESS) {
            return Optional.empty();
        }
        return Optional.of(auth.user().getUsername());
    }
}
