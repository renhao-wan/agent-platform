package io.github.renhaowan.platform.agent.auth.impl;

import io.github.renhaowan.platform.agent.auth.PasswordService;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PasswordServiceImpl implements PasswordService {

    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final int MAX_PASSWORD_LENGTH = 128;

    private final AppUserMapper userMapper;
    private final PasswordAuthenticator passwordAuthenticator;
    private final RbacAuditService auditService;

    @Override
    @Transactional
    public void changeOwnPassword(long userId, String oldPassword, String newPassword) {
        if (oldPassword == null || oldPassword.isEmpty()) {
            throw new IllegalArgumentException("原密码不能为空");
        }
        if (newPassword == null
                || newPassword.length() < MIN_PASSWORD_LENGTH
                || newPassword.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("密码长度需在 8-128 字符之间");
        }
        AppUser user = userMapper.selectById(userId);
        if (user == null || user.getStatus() == null || user.getStatus() != AppUser.STATUS_ENABLED) {
            throw new IllegalArgumentException("账号不存在或已停用");
        }
        PasswordAuthenticator.Result auth = passwordAuthenticator.authenticate(user.getUsername(), oldPassword);
        if (auth.outcome() == PasswordAuthenticator.Outcome.INVALID_CREDENTIALS) {
            throw new IllegalArgumentException("原密码错误");
        }
        if (auth.outcome() == PasswordAuthenticator.Outcome.DISABLED) {
            throw new IllegalArgumentException("账号已停用");
        }
        if (PasswordHasher.matches(newPassword, user.getPasswordHash())) {
            throw new IllegalArgumentException("新密码不能与原密码相同");
        }
        user.setPasswordHash(PasswordHasher.hash(newPassword));
        userMapper.updateById(user);
        auditService.record("user.password.change", "user", String.valueOf(userId),
                "修改本人密码", null);
    }
}
