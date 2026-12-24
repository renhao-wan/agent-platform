package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import io.github.renhaowan.platform.agent.auth.IdentityBindService;
import io.github.renhaowan.platform.agent.auth.IdentityCredentials;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import io.github.renhaowan.platform.agent.auth.IdentityProviderRegistry;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.IdentityBindCode;
import io.github.renhaowan.platform.agent.auth.entity.UserIdentity;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.IdentityBindCodeMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserIdentityMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class IdentityBindServiceImplTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-24T02:00:00Z"), ZoneOffset.UTC);
    private static final LocalDateTime NOW = LocalDateTime.ofInstant(CLOCK.instant(), ZoneOffset.UTC);

    private IdentityBindCodeMapper codeMapper;
    private UserIdentityMapper identityMapper;
    private AppUserMapper userMapper;
    private PasswordAuthenticator passwordAuthenticator;
    private RbacAuditService auditService;

    private IdentityProvider provider(String name, String label, String displayName) {
        return new IdentityProvider() {
            @Override public String provider() { return name; }
            @Override public String displayName() { return label; }
            @Override public boolean supportsDisplayNameLookup() { return displayName != null; }
            @Override public Optional<String> resolveDisplayName(String externalUserId) {
                return Optional.ofNullable(displayName);
            }
            @Override public Optional<String> verify(IdentityCredentials credentials) { return Optional.empty(); }
        };
    }

    private IdentityBindServiceImpl service(String baseUrl) {
        return new IdentityBindServiceImpl(codeMapper, identityMapper, userMapper,
                new IdentityProviderRegistry(java.util.List.of(provider("feishu", "飞书", "张三"))),
                passwordAuthenticator, auditService, baseUrl, 600, CLOCK);
    }

    @BeforeEach
    void setUp() {
        codeMapper = mock(IdentityBindCodeMapper.class);
        identityMapper = mock(UserIdentityMapper.class);
        userMapper = mock(AppUserMapper.class);
        passwordAuthenticator = mock(PasswordAuthenticator.class);
        auditService = mock(RbacAuditService.class);
    }

    private IdentityBindCode usableCode() {
        IdentityBindCode row = new IdentityBindCode();
        row.setId(11L);
        row.setProvider("feishu");
        row.setExternalUserId("ou_user");
        row.setExpiresAt(NOW.plusMinutes(5));
        return row;
    }

    private AppUser user(long id, String username) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setUsername(username);
        return u;
    }

    @Test
    void issueBindLinkCreatesHashedCodeAndInvalidatesOlderUnusedCodes() {
        Optional<String> link = service("https://ai.example.com/").issueBindLink("feishu", "ou_user");

        assertThat(link).isPresent();
        assertThat(link.get()).startsWith("https://ai.example.com/bind-account?code=");
        verify(codeMapper).delete(any(QueryWrapper.class));
        ArgumentCaptor<IdentityBindCode> captor = ArgumentCaptor.forClass(IdentityBindCode.class);
        verify(codeMapper).insert(captor.capture());
        String code = link.get().substring(link.get().indexOf("code=") + 5);
        assertThat(captor.getValue().getCodeHash()).hasSize(64).isNotEqualTo(code);
        assertThat(captor.getValue().getProvider()).isEqualTo("feishu");
        assertThat(captor.getValue().getExpiresAt()).isEqualTo(NOW.plusSeconds(600));
    }

    @Test
    void issueBindLinkReturnsEmptyWithoutPublicBaseUrl() {
        assertThat(service(" ").issueBindLink("feishu", "ou_user")).isEmpty();
        verify(codeMapper, never()).insert(any(IdentityBindCode.class));
    }

    @Test
    void bindCreatesSelfBoundIdentityWithDisplayName() {
        when(codeMapper.selectOne(any(QueryWrapper.class))).thenReturn(usableCode());
        when(passwordAuthenticator.authenticate("staff01", "pw123456"))
                .thenReturn(new PasswordAuthenticator.Result(
                        PasswordAuthenticator.Outcome.SUCCESS, user(7L, "staff01")));
        when(codeMapper.update(eq(null), any(UpdateWrapper.class))).thenReturn(1);
        when(identityMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);

        IdentityBindService.BindResult result = service("https://ai.example.com")
                .bind("code-raw", "staff01", "pw123456");

        assertThat(result.username()).isEqualTo("staff01");
        ArgumentCaptor<UserIdentity> captor = ArgumentCaptor.forClass(UserIdentity.class);
        verify(identityMapper).insert(captor.capture());
        assertThat(captor.getValue().getProvider()).isEqualTo("feishu");
        assertThat(captor.getValue().getExternalUserId()).isEqualTo("ou_user");
        assertThat(captor.getValue().getUserId()).isEqualTo(7L);
        assertThat(captor.getValue().getDisplayName()).isEqualTo("张三");
        assertThat(captor.getValue().getBoundVia()).isEqualTo(UserIdentity.BOUND_VIA_SELF);
        verify(auditService).record(eq("identity.self_bind"), eq("identity"), eq("feishu/ou_user"),
                anyString(), any());
    }

    @Test
    void bindRebindsExistingIdentityAndAuditsPreviousAccount() {
        when(codeMapper.selectOne(any(QueryWrapper.class))).thenReturn(usableCode());
        when(passwordAuthenticator.authenticate("staff01", "pw123456"))
                .thenReturn(new PasswordAuthenticator.Result(
                        PasswordAuthenticator.Outcome.SUCCESS, user(7L, "staff01")));
        when(codeMapper.update(eq(null), any(UpdateWrapper.class))).thenReturn(1);
        UserIdentity existing = new UserIdentity();
        existing.setId(3L);
        existing.setProvider("feishu");
        existing.setExternalUserId("ou_user");
        existing.setUserId(5L);
        when(identityMapper.selectOne(any(QueryWrapper.class))).thenReturn(existing);
        when(userMapper.selectById(5L)).thenReturn(user(5L, "olduser"));

        service("https://ai.example.com").bind("code-raw", "staff01", "pw123456");

        verify(identityMapper).updateById(existing);
        assertThat(existing.getUserId()).isEqualTo(7L);
        assertThat(existing.getBoundVia()).isEqualTo(UserIdentity.BOUND_VIA_SELF);
        ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
        verify(auditService).record(eq("identity.self_bind"), anyString(), anyString(), summary.capture(), any());
        assertThat(summary.getValue()).contains("staff01").contains("olduser");
    }

    @Test
    void wrongPasswordDoesNotConsumeCode() {
        when(codeMapper.selectOne(any(QueryWrapper.class))).thenReturn(usableCode());
        when(passwordAuthenticator.authenticate("staff01", "bad"))
                .thenReturn(new PasswordAuthenticator.Result(
                        PasswordAuthenticator.Outcome.INVALID_CREDENTIALS, null));

        assertThatThrownBy(() -> service("https://ai.example.com").bind("code-raw", "staff01", "bad"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("用户名或密码错误");
        verify(codeMapper, never()).update(any(), any(UpdateWrapper.class));
        verify(identityMapper, never()).insert(any(UserIdentity.class));
    }

    @Test
    void disabledAccountIsRejected() {
        when(codeMapper.selectOne(any(QueryWrapper.class))).thenReturn(usableCode());
        when(passwordAuthenticator.authenticate("staff01", "pw123456"))
                .thenReturn(new PasswordAuthenticator.Result(
                        PasswordAuthenticator.Outcome.DISABLED, user(7L, "staff01")));

        assertThatThrownBy(() -> service("https://ai.example.com").bind("code-raw", "staff01", "pw123456"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("已停用");
    }

    @Test
    void expiredOrUsedCodeIsRejected() {
        IdentityBindCode expired = usableCode();
        expired.setExpiresAt(NOW.minusSeconds(1));
        when(codeMapper.selectOne(any(QueryWrapper.class))).thenReturn(expired);

        assertThatThrownBy(() -> service("https://ai.example.com").inspect("code-raw"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("已失效");
    }

    @Test
    void inspectReturnsProviderLabelAndExpiry() {
        when(codeMapper.selectOne(any(QueryWrapper.class))).thenReturn(usableCode());

        IdentityBindService.BindCodeView view = service("https://ai.example.com").inspect("code-raw");

        assertThat(view.providerLabel()).isEqualTo("飞书");
        assertThat(view.expiresAt()).isEqualTo(NOW.plusMinutes(5));
    }
}
