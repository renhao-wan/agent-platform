package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.TooManyLoginAttemptsException;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 本地账号密码认证的唯一实现：登录与本地身份交换共用同一套限流、校验与旧摘要升级逻辑。
 * <p>
 * 顺序固定为：限流检查 → 查用户 → 密码校验（失败计数/成功清零）→ 启用状态判断 → 旧摘要升级。
 * 先验密码再判断停用，避免未认证请求通过响应差异探测账号是否停用；密码正确但账号停用时不计失败次数。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PasswordAuthenticator {

    public enum Outcome {
        SUCCESS,
        INVALID_CREDENTIALS,
        DISABLED
    }

    public record Result(Outcome outcome, AppUser user) {
    }

    private final AppUserMapper userMapper;
    private final LoginThrottle loginThrottle;

    public Result authenticate(String username, String rawPassword) {
        if (username == null || username.isBlank() || rawPassword == null || rawPassword.isEmpty()) {
            return new Result(Outcome.INVALID_CREDENTIALS, null);
        }
        String normalized = username.strip();
        if (loginThrottle.isBlocked(normalized)) {
            throw new TooManyLoginAttemptsException("登录尝试过于频繁，请 5 分钟后再试");
        }
        AppUser user = userMapper.selectOne(new QueryWrapper<AppUser>().eq("username", normalized));
        if (user == null || !PasswordHasher.matches(rawPassword, user.getPasswordHash())) {
            loginThrottle.onFailure(normalized);
            return new Result(Outcome.INVALID_CREDENTIALS, null);
        }
        loginThrottle.onSuccess(normalized);
        if (user.getStatus() == null || user.getStatus() != AppUser.STATUS_ENABLED) {
            return new Result(Outcome.DISABLED, user);
        }
        upgradeLegacyHash(user, rawPassword);
        return new Result(Outcome.SUCCESS, user);
    }

    /**
     * 旧库里的裸 SHA-256 摘要一旦验证通过就换成 PBKDF2——用户无感知，也不必强制改密。
     * 升级失败不回滚登录（凭证已经验证过），下次登录再试。
     */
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
