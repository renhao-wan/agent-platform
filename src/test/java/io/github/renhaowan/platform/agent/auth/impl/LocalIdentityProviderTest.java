package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.IdentityCredentials;
import io.github.renhaowan.platform.agent.auth.TooManyLoginAttemptsException;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 本地身份提供方：与登录共用限流（持有任一 api_client 凭证也不能绕过）、成功清零计数、
 * 旧 SHA-256 摘要验证通过后原地升级。
 */
@ExtendWith(MockitoExtension.class)
class LocalIdentityProviderTest {

    private static final String ADMIN_HASH =
            "pbkdf2$210000$k4qXz92OxljgfDqd9oDvhg==$jM4Skfi2GLyTL7++zGFTy3/XsHePsouva0OYMMC2gWg=";
    private static final String LEGACY_ADMIN_HASH =
            "240be518fabd2724ddb6f04eeb1da5967448d7e831c08c8fa822809f74c720a9";

    @Mock
    private AppUserMapper userMapper;

    private LoginThrottle throttle;
    private LocalIdentityProvider provider;

    @BeforeEach
    void setUp() {
        throttle = new LoginThrottle();
        provider = new LocalIdentityProvider(new PasswordAuthenticator(userMapper, throttle));
    }

    private static IdentityCredentials request(String username, String password) {
        return IdentityCredentials.local(username, password);
    }

    private static AppUser user(String username, String hash, int status) {
        AppUser user = new AppUser();
        user.setId(1L);
        user.setUsername(username);
        user.setPasswordHash(hash);
        user.setStatus(status);
        return user;
    }

    @Test
    void repeatedWrongPasswordsAreThrottledOnExchangePath() {
        when(userMapper.selectOne(any())).thenReturn(user("admin", ADMIN_HASH, AppUser.STATUS_ENABLED));

        for (int i = 0; i < 5; i++) {
            assertThat(provider.verify(request("admin", "wrong-pass"))).isEmpty();
        }
        assertThatThrownBy(() -> provider.verify(request("admin", "wrong-pass")))
                .isInstanceOf(TooManyLoginAttemptsException.class)
                .hasMessageContaining("频繁");
    }

    @Test
    void successfulVerificationResetsFailureCounter() {
        when(userMapper.selectOne(any())).thenReturn(user("admin", ADMIN_HASH, AppUser.STATUS_ENABLED));
        for (int i = 0; i < 4; i++) {
            provider.verify(request("admin", "wrong-pass"));
        }
        assertThat(throttle.isBlocked("admin")).isFalse();

        assertThat(provider.verify(request("admin", "admin123"))).contains("admin");
        assertThat(throttle.isBlocked("admin")).isFalse();

        for (int i = 0; i < 4; i++) {
            provider.verify(request("admin", "wrong-pass"));
        }
        assertThat(throttle.isBlocked("admin")).isFalse();
    }

    @Test
    void legacySha256DigestIsUpgradedOnSuccessfulVerify() {
        when(userMapper.selectOne(any())).thenReturn(user("admin", LEGACY_ADMIN_HASH, AppUser.STATUS_ENABLED));

        assertThat(provider.verify(request("admin", "admin123"))).contains("admin");

        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(userMapper).updateById(captor.capture());
        assertThat(PasswordHasher.isLegacy(captor.getValue().getPasswordHash())).isFalse();
        assertThat(PasswordHasher.matches("admin123", captor.getValue().getPasswordHash())).isTrue();
    }

    @Test
    void disabledAccountStillReturnsVerifiedIdentityWithoutUpgradingHash() {
        when(userMapper.selectOne(any())).thenReturn(user("admin", LEGACY_ADMIN_HASH, 0));

        assertThat(provider.verify(request("admin", "admin123"))).contains("admin");
        verify(userMapper, never()).updateById(any(AppUser.class));
    }

    @Test
    void blankCredentialsReturnEmptyWithoutCountingFailure() {
        assertThat(provider.verify(request(" ", "admin123"))).isEmpty();
        assertThat(provider.verify(request("admin", " "))).isEmpty();
        assertThat(throttle.trackedUsers()).isZero();
    }

    @Test
    void platformIdentityIsAutoProvisionedAndNotDisplayNameResolvable() {
        assertThat(provider.autoProvisionedIdentity()).isTrue();
        assertThat(provider.supportsDisplayNameLookup()).isFalse();
        assertThat(provider.resolveDisplayName("admin")).isEmpty();
    }
}
