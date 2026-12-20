package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.ExchangeRequest;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import io.github.renhaowan.platform.agent.auth.TooManyLoginAttemptsException;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 本地账号身份提供方：校验用户名 + 密码，验签通过后返回外部用户号 = 用户名。
 * <p>
 * 供管理脚本或外部客户端经 {@code /api/v1/auth/exchange} 以本地账号换取绑定调用方的 JWT；
 * 控制台自身的登录仍走 {@code /api/v1/auth/login}。两条路径共用 {@link LoginThrottle}
 * 按用户名计数，避免持有任一 {@code api_client} 凭证的调用方借交换接口绕过登录限流爆破密码。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocalIdentityProvider implements IdentityProvider {

    public static final String PROVIDER = "local";

    private final AppUserMapper userMapper;
    private final LoginThrottle loginThrottle;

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
        String username = request.username().strip();
        if (loginThrottle.isBlocked(username)) {
            throw new TooManyLoginAttemptsException("登录尝试过于频繁，请 5 分钟后再试");
        }
        AppUser user = userMapper.selectOne(new QueryWrapper<AppUser>().eq("username", username));
        if (user == null || user.getStatus() == null || user.getStatus() != AppUser.STATUS_ENABLED) {
            loginThrottle.onFailure(username);
            return Optional.empty();
        }
        if (!PasswordHasher.matches(request.password(), user.getPasswordHash())) {
            loginThrottle.onFailure(username);
            return Optional.empty();
        }
        loginThrottle.onSuccess(username);
        upgradeLegacyHash(user, request.password());
        return Optional.of(user.getUsername());
    }

    /** 与登录路径一致：旧裸 SHA-256 摘要验证通过后原地升级为 PBKDF2，失败不影响本次凭证已通过的事实。 */
    private void upgradeLegacyHash(AppUser user, String password) {
        if (!PasswordHasher.isLegacy(user.getPasswordHash())) {
            return;
        }
        try {
            user.setPasswordHash(PasswordHasher.hash(password));
            userMapper.updateById(user);
        } catch (Exception e) {
            log.warn("密码摘要升级失败，用户 {}：{}", user.getUsername(), e.getMessage());
        }
    }
}
