package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.ExchangeRequest;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 本地账号身份提供方：校验用户名 + 密码，验签通过后返回外部用户号 = 用户名。
 * <p>
 * 供管理脚本或外部客户端经 {@code /api/v1/auth/exchange} 以本地账号换取绑定调用方的 JWT；
 * 控制台自身的登录仍走 {@code /api/v1/auth/login}。
 */
@Component
@RequiredArgsConstructor
public class LocalIdentityProvider implements IdentityProvider {

    public static final String PROVIDER = "local";

    private final AppUserMapper userMapper;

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
        AppUser user = userMapper.selectOne(new QueryWrapper<AppUser>()
                .eq("username", request.username().strip()));
        if (user == null || user.getStatus() == null || user.getStatus() != AppUser.STATUS_ENABLED) {
            return Optional.empty();
        }
        if (!PasswordHasher.matches(request.password(), user.getPasswordHash())) {
            return Optional.empty();
        }
        return Optional.of(user.getUsername());
    }
}
