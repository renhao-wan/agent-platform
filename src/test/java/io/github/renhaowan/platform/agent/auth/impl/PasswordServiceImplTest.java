package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PasswordServiceImplTest {

    /** admin123 的 PBKDF2 摘要（与 data.sql 种子一致）。 */
    private static final String ADMIN_HASH =
            "pbkdf2$210000$k4qXz92OxljgfDqd9oDvhg==$jM4Skfi2GLyTL7++zGFTy3/XsHePsouva0OYMMC2gWg=";

    @Mock
    private AppUserMapper userMapper;
    @Mock
    private PasswordAuthenticator passwordAuthenticator;
    @Mock
    private RbacAuditService auditService;

    private PasswordServiceImpl service() {
        return new PasswordServiceImpl(userMapper, passwordAuthenticator, auditService);
    }

    private static AppUser user(long id, String username, String hash, int status) {
        AppUser user = new AppUser();
        user.setId(id);
        user.setUsername(username);
        user.setPasswordHash(hash);
        user.setStatus(status);
        return user;
    }

    private static PasswordAuthenticator.Result success(AppUser user) {
        return new PasswordAuthenticator.Result(PasswordAuthenticator.Outcome.SUCCESS, user);
    }

    @Test
    void changeOwnPasswordVerifiesOldPasswordUpdatesHashAndAudits() {
        AppUser user = user(7L, "admin", ADMIN_HASH, AppUser.STATUS_ENABLED);
        when(userMapper.selectById(7L)).thenReturn(user);
        when(passwordAuthenticator.authenticate("admin", "admin123")).thenReturn(success(user));

        service().changeOwnPassword(7L, "admin123", "newpass456");

        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(userMapper).updateById(captor.capture());
        assertThat(PasswordHasher.matches("newpass456", captor.getValue().getPasswordHash())).isTrue();
        assertThat(PasswordHasher.matches("admin123", captor.getValue().getPasswordHash())).isFalse();
        verify(auditService).record("user.password.change", "user", "7", "修改本人密码", null);
    }

    @Test
    void wrongOldPasswordIsRejectedWithoutUpdating() {
        AppUser user = user(7L, "admin", ADMIN_HASH, AppUser.STATUS_ENABLED);
        when(userMapper.selectById(7L)).thenReturn(user);
        when(passwordAuthenticator.authenticate("admin", "wrongpass")).thenReturn(
                new PasswordAuthenticator.Result(PasswordAuthenticator.Outcome.INVALID_CREDENTIALS, null));

        assertThatThrownBy(() -> service().changeOwnPassword(7L, "wrongpass", "newpass456"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("原密码错误");
        verify(userMapper, never()).updateById(any(AppUser.class));
        verifyNoInteractions(auditService);
    }

    @Test
    void invalidNewPasswordIsRejectedBeforeAnyLookup() {
        assertThatThrownBy(() -> service().changeOwnPassword(7L, "admin123", "short"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("密码长度需在 8-128 字符之间");
        verifyNoInteractions(userMapper, passwordAuthenticator, auditService);
    }

    @Test
    void samePasswordIsRejected() {
        AppUser user = user(7L, "admin", ADMIN_HASH, AppUser.STATUS_ENABLED);
        when(userMapper.selectById(7L)).thenReturn(user);
        when(passwordAuthenticator.authenticate("admin", "admin123")).thenReturn(success(user));

        assertThatThrownBy(() -> service().changeOwnPassword(7L, "admin123", "admin123"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("新密码不能与原密码相同");
        verify(userMapper, never()).updateById(any(AppUser.class));
        verifyNoInteractions(auditService);
    }

    @Test
    void disabledAccountCannotChangePassword() {
        when(userMapper.selectById(7L)).thenReturn(user(7L, "admin", ADMIN_HASH, 0));

        assertThatThrownBy(() -> service().changeOwnPassword(7L, "admin123", "newpass456"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("账号不存在或已停用");
        verifyNoInteractions(passwordAuthenticator, auditService);
    }
}
