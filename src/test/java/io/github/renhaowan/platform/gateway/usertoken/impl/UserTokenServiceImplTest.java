package io.github.renhaowan.platform.gateway.usertoken.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.common.credential.CredentialAad;
import io.github.renhaowan.platform.common.credential.CredentialEncryption;
import io.github.renhaowan.platform.gateway.credential.CredentialUnavailableException;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import io.github.renhaowan.platform.gateway.usertoken.OAuthClientConfig;
import io.github.renhaowan.platform.gateway.usertoken.OAuthTokenClient;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenProperties;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenVerificationException;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenVerifier;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserToken;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenBindCode;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenOAuthState;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenBindCodeMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenOAuthStateMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class UserTokenServiceImplTest {

    private static final String TEST_KEY = Base64.getEncoder()
            .encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
    private static final Instant NOW_INSTANT = Instant.parse("2026-12-20T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW_INSTANT, ZoneOffset.UTC);
    private static final String SOURCE = "iot";
    private static final long USER_ID = 42L;

    private final SourceConnectionService connectionService = mock(SourceConnectionService.class);
    private final UserTokenMapper tokenMapper = mock(UserTokenMapper.class);
    private final UserTokenBindCodeMapper bindCodeMapper = mock(UserTokenBindCodeMapper.class);
    private final UserTokenOAuthStateMapper oauthStateMapper = mock(UserTokenOAuthStateMapper.class);
    private final AppUserMapper appUserMapper = mock(AppUserMapper.class);
    private final ToolSourceMapper toolSourceMapper = mock(ToolSourceMapper.class);
    private final CredentialEncryption encryption = new CredentialEncryption(TEST_KEY, "");
    private final UserTokenVerifier verifier = mock(UserTokenVerifier.class);
    private final OAuthTokenClient oauthTokenClient = mock(OAuthTokenClient.class);
    private final UserTokenProperties properties = new UserTokenProperties();
    private final UserTokenServiceImpl service;

    private SourceConnection connection;
    private ToolSource source;

    UserTokenServiceImplTest() {
        service = new UserTokenServiceImpl(connectionService, tokenMapper, bindCodeMapper, oauthStateMapper,
                appUserMapper, toolSourceMapper, encryption, verifier, oauthTokenClient, properties, CLOCK);
    }

    @BeforeEach
    void setUp() {
        properties.setBindPageBaseUrl("https://platform.example.com/");
        connection = SourceConnection.defaultFor(SOURCE);
        connection.setIdentityMode(SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        connection.setUserTokenVerifyUrl("http://iot.local/api/me");
        connection.setUserTokenUsernameJsonPath("data.username");
        when(connectionService.findConnection(SOURCE)).thenReturn(Optional.of(connection));

        source = new ToolSource();
        source.setSourceKey(SOURCE);
        source.setEnabled(1);
        source.setStatus(ToolSource.STATUS_OK);
        when(toolSourceMapper.selectById(SOURCE)).thenReturn(source);
        when(toolSourceMapper.selectList(any())).thenReturn(List.of(source));

        AppUser user = new AppUser();
        user.setId(USER_ID);
        user.setUsername("staff01");
        when(appUserMapper.selectById(USER_ID)).thenReturn(user);
        when(appUserMapper.selectBatchIds(any())).thenReturn(List.of(user));
    }

    @Test
    void issueBindLinkStoresOnlyHashAndReturnsOneTimeUrl() {
        String link = service.issueBindLink(SOURCE, USER_ID);

        assertThat(link).startsWith("https://platform.example.com/bind-token?code=");
        String code = link.substring(link.indexOf("code=") + 5);
        ArgumentCaptor<UserTokenBindCode> captor = ArgumentCaptor.forClass(UserTokenBindCode.class);
        verify(bindCodeMapper).insert(captor.capture());
        UserTokenBindCode saved = captor.getValue();
        assertThat(saved.getCodeHash()).isEqualTo(UserTokenServiceImpl.sha256(code))
                .isNotEqualTo(code).hasSize(64);
        assertThat(saved.getSourceKey()).isEqualTo(SOURCE);
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getExpiresAt()).isEqualTo(LocalDateTime.now(CLOCK).plusSeconds(600));
        verify(bindCodeMapper).delete(any());
    }

    @Test
    void issueBindLinkFailsExplicitlyWhenPublicBaseUrlMissing() {
        properties.setBindPageBaseUrl("  ");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.issueBindLink(SOURCE, USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PLATFORM_PUBLIC_BASE_URL");
    }

    @Test
    void issueBindLinkPicksSingleSourceWhenOmittedAndRejectsAmbiguous() {
        String link = service.issueBindLink(null, USER_ID);
        assertThat(link).contains("/bind-token?code=");

        ToolSource second = new ToolSource();
        second.setSourceKey("erp");
        second.setEnabled(1);
        second.setStatus(ToolSource.STATUS_OK);
        when(toolSourceMapper.selectList(any())).thenReturn(List.of(source, second));
        when(connectionService.findConnection("erp")).thenReturn(Optional.of(SourceConnection.defaultFor("erp")));
        SourceConnection erpConnection = SourceConnection.defaultFor("erp");
        erpConnection.setIdentityMode(SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        when(connectionService.findConnection("erp")).thenReturn(Optional.of(erpConnection));

        assertThatThrownBy(() -> service.issueBindLink(null, USER_ID))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("请指定").hasMessageContaining("erp");
    }

    @Test
    void issueBindLinkRejectsNonPerUserSourceAndIncompleteConfig() {
        SourceConnection delegation = SourceConnection.defaultFor(SOURCE);
        when(connectionService.findConnection(SOURCE)).thenReturn(Optional.of(delegation));
        assertThatThrownBy(() -> service.issueBindLink(SOURCE, USER_ID))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未启用个人令牌模式");

        when(connectionService.findConnection(SOURCE)).thenReturn(Optional.of(connection));
        connection.setUserTokenVerifyUrl(null);
        assertThatThrownBy(() -> service.issueBindLink(SOURCE, USER_ID))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("绑定配置不完整");
    }

    @Test
    void inspectBindCodeReturnsDisplayInfoWithoutToken() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        UserToken existing = token(USER_ID, "cipher", UserToken.STATUS_ACTIVE);
        existing.setBackendUsername("zhang");
        when(tokenMapper.selectOne(any())).thenReturn(existing);

        UserTokenService.BindCodeView view = service.inspectBindCode("code-123");

        assertThat(view.sourceKey()).isEqualTo(SOURCE);
        assertThat(view.platformUsername()).isEqualTo("staff01");
        assertThat(view.backendUsername()).isEqualTo("zhang");
        assertThat(view.status()).isEqualTo(UserToken.STATUS_ACTIVE);
        assertThat(view.oauthAvailable()).isFalse();
        assertThat(view.expiresAt()).isEqualTo(row.getExpiresAt());
        assertThat(view.toString()).doesNotContain("code-123").doesNotContain("cipher");
    }

    @Test
    void inspectBindCodeReportsOAuthAvailableOnlyForConfiguredPerUserSource() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        when(connectionService.resolveCredential(SOURCE, SourceConnectionService.PURPOSE_OAUTH_CLIENT))
                .thenReturn(Optional.of(oauthCredential()));

        UserTokenService.BindCodeView view = service.inspectBindCode("code-123");

        assertThat(view.oauthAvailable()).isTrue();
    }

    @Test
    void inspectBindCodeReportsUnreadableOAuthCredentialInsteadOfHidingIt() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        when(connectionService.resolveCredential(SOURCE, SourceConnectionService.PURPOSE_OAUTH_CLIENT))
                .thenThrow(new CredentialUnavailableException("凭证无法解密"));

        UserTokenService.BindCodeView view = service.inspectBindCode("code-123");

        assertThat(view.oauthAvailable()).isFalse();
        assertThat(view.oauthError()).contains("凭据无法解密");
    }

    @Test
    void startOAuthReportsInvalidAndUnreadableOAuthConfigExplicitly() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        when(connectionService.resolveCredential(SOURCE, SourceConnectionService.PURPOSE_OAUTH_CLIENT))
                .thenReturn(Optional.of(new SourceConnectionService.ResolvedCredential(
                        OAuthClientConfig.STRATEGY_TYPE,
                        Map.of(OAuthClientConfig.CONFIG_AUTHORIZE_URL, "https://iot.example.com/oauth/authorize",
                                OAuthClientConfig.CONFIG_TOKEN_URL, "https://iot.example.com/oauth/token"),
                        Map.of(OAuthClientConfig.CONFIG_CLIENT_SECRET, "client-secret"))));
        assertThatThrownBy(() -> service.startOAuth("code-123"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("配置不完整或无效");

        when(connectionService.resolveCredential(SOURCE, SourceConnectionService.PURPOSE_OAUTH_CLIENT))
                .thenThrow(new CredentialUnavailableException("凭证无法解密"));
        assertThatThrownBy(() -> service.startOAuth("code-123"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("凭据无法解密");
        verify(oauthStateMapper, never()).insert(any(UserTokenOAuthState.class));
    }

    @Test
    void completeOAuthPreservesUpstreamVerificationFailureKindAndMessage() {
        UserTokenBindCode bindRow = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(oauthStateMapper.selectOne(any())).thenReturn(oauthState(bindRow.getId()));
        when(oauthStateMapper.update(any(), any())).thenReturn(1);
        when(connectionService.resolveCredential(SOURCE, SourceConnectionService.PURPOSE_OAUTH_CLIENT))
                .thenReturn(Optional.of(oauthCredential()));
        OAuthClientConfig config = OAuthClientConfig.parse(oauthCredential());
        when(oauthTokenClient.exchange(config, "auth-code",
                "https://platform.example.com/api/v1/user-tokens/oauth/callback", SOURCE))
                .thenReturn(new OAuthTokenClient.TokenResponse("oauth-access", null));
        when(verifier.verify(connection, "oauth-access"))
                .thenThrow(new UserTokenVerificationException("业务系统暂时不可用，请稍后重试",
                        UserTokenVerificationException.Kind.UPSTREAM));

        assertThatThrownBy(() -> service.completeOAuth("state-1", "auth-code", null))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessage("业务系统暂时不可用，请稍后重试")
                .satisfies(error -> assertThat(((UserTokenVerificationException) error).kind())
                        .isEqualTo(UserTokenVerificationException.Kind.UPSTREAM));

        verify(bindCodeMapper, never()).update(any(), any());
        verify(tokenMapper, never()).insert(any(UserToken.class));
    }

    @Test
    void startOAuthStoresHashedOneTimeStateAndBuildsAuthorizeUrl() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        when(connectionService.resolveCredential(SOURCE, SourceConnectionService.PURPOSE_OAUTH_CLIENT))
                .thenReturn(Optional.of(oauthCredential()));

        String authorizeUrl = service.startOAuth("code-123");

        assertThat(authorizeUrl).startsWith("https://iot.example.com/oauth/authorize?response_type=code")
                .contains("client_id=iot-client")
                .contains("redirect_uri=https%3A%2F%2Fplatform.example.com%2Fapi%2Fv1%2Fuser-tokens%2Foauth%2Fcallback")
                .contains("state=")
                .contains("scope=openid+profile");
        ArgumentCaptor<UserTokenOAuthState> captor = ArgumentCaptor.forClass(UserTokenOAuthState.class);
        verify(oauthStateMapper).insert(captor.capture());
        UserTokenOAuthState saved = captor.getValue();
        String state = org.springframework.web.util.UriUtils.decode(
                authorizeUrl.substring(authorizeUrl.indexOf("&state=") + 7,
                        authorizeUrl.indexOf("&scope=")), StandardCharsets.UTF_8);
        assertThat(saved.getStateHash()).isEqualTo(UserTokenServiceImpl.sha256(state))
                .isNotEqualTo(state).hasSize(64);
        assertThat(saved.getBindCodeId()).isEqualTo(row.getId());
        assertThat(saved.getExpiresAt()).isEqualTo(row.getExpiresAt());
    }

    @Test
    void startOAuthRejectsMissingOAuthConfigAndNonPerUserSource() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        when(connectionService.resolveCredential(SOURCE, SourceConnectionService.PURPOSE_OAUTH_CLIENT))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.startOAuth("code-123"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未配置 OAuth");

        when(connectionService.findConnection(SOURCE))
                .thenReturn(Optional.of(SourceConnection.defaultFor(SOURCE)));
        assertThatThrownBy(() -> service.startOAuth("code-123"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未启用个人令牌模式");
        verify(oauthStateMapper, never()).insert(any(UserTokenOAuthState.class));
    }

    @Test
    void completeOAuthExchangesVerifiesAndStoresAccessAndRefreshTokens() {
        UserTokenBindCode bindRow = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(oauthStateMapper.selectOne(any())).thenReturn(oauthState(bindRow.getId()));
        when(oauthStateMapper.update(any(), any())).thenReturn(1);
        when(connectionService.resolveCredential(SOURCE, SourceConnectionService.PURPOSE_OAUTH_CLIENT))
                .thenReturn(Optional.of(oauthCredential()));
        OAuthClientConfig config = OAuthClientConfig.parse(oauthCredential());
        when(oauthTokenClient.exchange(config, "auth-code",
                "https://platform.example.com/api/v1/user-tokens/oauth/callback", SOURCE))
                .thenReturn(new OAuthTokenClient.TokenResponse("oauth-access", "oauth-refresh"));
        when(verifier.verify(connection, "oauth-access")).thenReturn("wang.wu");
        when(bindCodeMapper.update(any(), any())).thenReturn(1);
        when(tokenMapper.selectOne(any())).thenReturn(null);

        UserTokenService.BindResult result = service.completeOAuth("state-1", " auth-code ", null);

        assertThat(result.sourceKey()).isEqualTo(SOURCE);
        assertThat(result.backendUsername()).isEqualTo("wang.wu");
        assertThat(result.status()).isEqualTo(UserTokenService.STATUS_ACTIVE);
        ArgumentCaptor<UserToken> captor = ArgumentCaptor.forClass(UserToken.class);
        verify(tokenMapper).insert(captor.capture());
        UserToken saved = captor.getValue();
        assertThat(encryption.decrypt(saved.getTokenCiphertext(), CredentialAad.userToken(SOURCE, USER_ID)))
                .isEqualTo("oauth-access");
        assertThat(encryption.decrypt(saved.getRefreshTokenCiphertext(),
                CredentialAad.userRefreshToken(SOURCE, USER_ID))).isEqualTo("oauth-refresh");
        assertThat(saved.getTokenCiphertext()).doesNotContain("oauth-access");
        assertThat(saved.getRefreshTokenCiphertext()).doesNotContain("oauth-refresh");
        verify(bindCodeMapper).update(any(), any());
    }

    @Test
    void completeOAuthConsumesStateButDoesNotConsumeBindCodeWhenVerificationFails() {
        UserTokenBindCode bindRow = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(oauthStateMapper.selectOne(any())).thenReturn(oauthState(bindRow.getId()));
        when(oauthStateMapper.update(any(), any())).thenReturn(1);
        when(connectionService.resolveCredential(SOURCE, SourceConnectionService.PURPOSE_OAUTH_CLIENT))
                .thenReturn(Optional.of(oauthCredential()));
        OAuthClientConfig config = OAuthClientConfig.parse(oauthCredential());
        when(oauthTokenClient.exchange(config, "auth-code",
                "https://platform.example.com/api/v1/user-tokens/oauth/callback", SOURCE))
                .thenReturn(new OAuthTokenClient.TokenResponse("bad-access", null));
        when(verifier.verify(connection, "bad-access"))
                .thenThrow(new UserTokenVerificationException("个人令牌无效或已过期，请检查后重试",
                        UserTokenVerificationException.Kind.TOKEN_INVALID));

        assertThatThrownBy(() -> service.completeOAuth("state-1", "auth-code", null))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessage("授权令牌校验失败，请重新发起绑定");

        verify(bindCodeMapper, never()).update(any(), any());
        verify(tokenMapper, never()).insert(any(UserToken.class));
        verify(tokenMapper, never()).updateById(any(UserToken.class));
    }

    @Test
    void completeOAuthRejectsProviderErrorWithoutCallingTokenEndpoint() {
        UserTokenBindCode bindRow = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(oauthStateMapper.selectOne(any())).thenReturn(oauthState(bindRow.getId()));
        when(oauthStateMapper.update(any(), any())).thenReturn(1);

        assertThatThrownBy(() -> service.completeOAuth("state-1", null, "access_denied"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("授权未完成");

        verify(oauthTokenClient, never()).exchange(any(), anyString(), anyString(), anyString());
        verify(bindCodeMapper, never()).update(any(), any());
        verify(tokenMapper, never()).insert(any(UserToken.class));
    }

    @Test
    void completeOAuthRejectsUnknownExpiredOrReplayedState() {
        when(oauthStateMapper.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> service.completeOAuth("unknown", "auth-code", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无效或已过期");

        UserTokenOAuthState used = oauthState(7L);
        used.setUsedAt(LocalDateTime.now(CLOCK).minusSeconds(1));
        when(oauthStateMapper.selectOne(any())).thenReturn(used);
        assertThatThrownBy(() -> service.completeOAuth("state-1", "auth-code", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无效或已过期");

        UserTokenOAuthState raced = oauthState(7L);
        when(oauthStateMapper.selectOne(any())).thenReturn(raced);
        when(oauthStateMapper.update(any(), any())).thenReturn(0);
        assertThatThrownBy(() -> service.completeOAuth("state-1", "auth-code", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无效或已过期");

        verify(oauthTokenClient, never()).exchange(any(), anyString(), anyString(), anyString());
    }

    @Test
    void bindVerifiesTokenEncryptsAndConsumesCode() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        when(verifier.verify(connection, "personal-token")).thenReturn("zhang.san");
        when(bindCodeMapper.update(any(), any())).thenReturn(1);
        when(tokenMapper.selectOne(any())).thenReturn(null);

        UserTokenService.BindResult result = service.bind("code-123", " personal-token ");

        assertThat(result.sourceKey()).isEqualTo(SOURCE);
        assertThat(result.backendUsername()).isEqualTo("zhang.san");
        assertThat(result.status()).isEqualTo(UserTokenService.STATUS_ACTIVE);
        assertThat(result.boundAt()).isEqualTo(LocalDateTime.now(CLOCK));
        ArgumentCaptor<UserToken> captor = ArgumentCaptor.forClass(UserToken.class);
        verify(tokenMapper).insert(captor.capture());
        UserToken saved = captor.getValue();
        assertThat(saved.getSourceKey()).isEqualTo(SOURCE);
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getStatus()).isEqualTo(UserTokenService.STATUS_ACTIVE);
        assertThat(saved.getBackendUsername()).isEqualTo("zhang.san");
        assertThat(saved.getTokenCiphertext()).startsWith("enc:v1:")
                .doesNotContain("personal-token");
        assertThat(encryption.decrypt(saved.getTokenCiphertext(), CredentialAad.userToken(SOURCE, USER_ID)))
                .isEqualTo("personal-token");
        assertThat(result.toString()).doesNotContain("personal-token");
    }

    @Test
    void bindReplacesExistingBindingAndClearsPreviousInvalidReason() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        when(verifier.verify(connection, "new-token")).thenReturn("li.si");
        when(bindCodeMapper.update(any(), any())).thenReturn(1);
        UserToken existing = token(USER_ID, "old-cipher", UserToken.STATUS_INVALID);
        existing.setStatusReason("业务系统返回 401");
        when(tokenMapper.selectOne(any())).thenReturn(existing);

        service.bind("code-123", "new-token");

        ArgumentCaptor<UserToken> captor = ArgumentCaptor.forClass(UserToken.class);
        verify(tokenMapper).updateById(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(UserTokenService.STATUS_ACTIVE);
        assertThat(captor.getValue().getStatusReason()).isNull();
        assertThat(captor.getValue().getBackendUsername()).isEqualTo("li.si");
        assertThat(encryption.decrypt(captor.getValue().getTokenCiphertext(),
                CredentialAad.userToken(SOURCE, USER_ID))).isEqualTo("new-token");
        verify(tokenMapper, never()).insert(any(UserToken.class));
    }

    @Test
    void bindRejectsSourceThatIsNoLongerPerUserToken() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        when(connectionService.findConnection(SOURCE))
                .thenReturn(Optional.of(SourceConnection.defaultFor(SOURCE)));

        assertThatThrownBy(() -> service.bind("code-123", "personal-token"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未启用个人令牌模式");
        verify(verifier, never()).verify(any(), anyString());
        verify(bindCodeMapper, never()).update(any(), any());
    }

    @Test
    void failedVerificationDoesNotConsumeCodeOrStoreToken() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        when(verifier.verify(connection, "bad-token"))
                .thenThrow(new UserTokenVerificationException("个人令牌无效或已过期，请检查后重试",
                        UserTokenVerificationException.Kind.TOKEN_INVALID));

        assertThatThrownBy(() -> service.bind("code-123", "bad-token"))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessageContaining("个人令牌无效或已过期");

        verify(bindCodeMapper, never()).update(any(), any());
        verify(tokenMapper, never()).insert(any(UserToken.class));
    }

    @Test
    void alreadyUsedCodeRejectsWithoutStoringToken() {
        UserTokenBindCode row = bindCode("code-123", LocalDateTime.now(CLOCK).plusMinutes(5));
        when(bindCodeMapper.selectOne(any())).thenReturn(row);
        when(verifier.verify(connection, "token")).thenReturn("zhang");
        when(bindCodeMapper.update(any(), any())).thenReturn(0);

        assertThatThrownBy(() -> service.bind("code-123", "token"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已使用或已过期");
        verify(tokenMapper, never()).insert(any(UserToken.class));
    }

    @Test
    void expiredAndUnknownCodesAreRejected() {
        UserTokenBindCode expired = bindCode("old-code", LocalDateTime.now(CLOCK).minusSeconds(1));
        when(bindCodeMapper.selectOne(any())).thenReturn(expired);
        assertThatThrownBy(() -> service.inspectBindCode("old-code"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无效或已过期");

        when(bindCodeMapper.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> service.bind("unknown", "token"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无效或已过期");
        verify(verifier, never()).verify(any(), anyString());
    }

    @Test
    void blankTokenIsRejectedBeforeCodeLookup() {
        assertThatThrownBy(() -> service.bind("code-123", "  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能为空");
        verify(bindCodeMapper, never()).selectOne(any());
    }

    @Test
    void resolveReturnsActiveTokenMissingOrInvalid() {
        when(tokenMapper.selectOne(any())).thenReturn(null);
        assertThat(service.resolveForInvocation(SOURCE, USER_ID).status())
                .isEqualTo(UserTokenService.Resolution.Status.MISSING);

        String cipher = encryption.encrypt("active-token", CredentialAad.userToken(SOURCE, USER_ID));
        UserToken active = token(USER_ID, cipher, UserToken.STATUS_ACTIVE);
        active.setBackendUsername("zhang");
        when(tokenMapper.selectOne(any())).thenReturn(active);
        UserTokenService.Resolution resolved = service.resolveForInvocation(SOURCE, USER_ID);
        assertThat(resolved.status()).isEqualTo(UserTokenService.Resolution.Status.ACTIVE);
        assertThat(resolved.token()).isEqualTo("active-token");
        assertThat(resolved.backendUsername()).isEqualTo("zhang");

        UserToken invalid = token(USER_ID, cipher, UserToken.STATUS_INVALID);
        invalid.setStatusReason("业务系统返回 401");
        when(tokenMapper.selectOne(any())).thenReturn(invalid);
        UserTokenService.Resolution denied = service.resolveForInvocation(SOURCE, USER_ID);
        assertThat(denied.status()).isEqualTo(UserTokenService.Resolution.Status.INVALID);
        assertThat(denied.reason()).isEqualTo("业务系统返回 401");

        UserToken corrupt = token(USER_ID, "enc:v1:deadbeef:AAAA", UserToken.STATUS_ACTIVE);
        when(tokenMapper.selectOne(any())).thenReturn(corrupt);
        assertThat(service.resolveForInvocation(SOURCE, USER_ID).status())
                .isEqualTo(UserTokenService.Resolution.Status.INVALID);
    }

    @Test
    void tokenStatusReflectsBindingStateWithoutReturningToken() {
        when(tokenMapper.selectOne(any())).thenReturn(null);
        assertThat(service.tokenStatus(SOURCE, USER_ID))
                .isEqualTo(UserTokenService.TokenStatus.MISSING);

        String cipher = encryption.encrypt("active-token", CredentialAad.userToken(SOURCE, USER_ID));
        when(tokenMapper.selectOne(any())).thenReturn(token(USER_ID, cipher, UserToken.STATUS_ACTIVE));
        assertThat(service.tokenStatus(SOURCE, USER_ID))
                .isEqualTo(UserTokenService.TokenStatus.ACTIVE);

        when(tokenMapper.selectOne(any())).thenReturn(token(USER_ID, cipher, UserToken.STATUS_INVALID));
        assertThat(service.tokenStatus(SOURCE, USER_ID))
                .isEqualTo(UserTokenService.TokenStatus.INVALID);
    }

    @Test
    void markInvalidClearsTokenForMatchingFailedTokenOnly() {
        String cipher = encryption.encrypt("used-token", CredentialAad.userToken(SOURCE, USER_ID));
        UserToken row = token(USER_ID, cipher, UserToken.STATUS_ACTIVE);
        when(tokenMapper.selectOne(any())).thenReturn(row);
        when(tokenMapper.update(any(), any())).thenReturn(1);

        service.markInvalid(SOURCE, USER_ID, "used-token", "业务系统返回 401（令牌失效）");

        verify(tokenMapper).update(eq(null), any());

        // 期间已重新绑定新令牌：旧请求的 401 不能把新令牌标记失效
        org.mockito.Mockito.clearInvocations(tokenMapper);
        String newCipher = encryption.encrypt("new-token", CredentialAad.userToken(SOURCE, USER_ID));
        UserToken rebound = token(USER_ID, newCipher, UserToken.STATUS_ACTIVE);
        when(tokenMapper.selectOne(any())).thenReturn(rebound);
        service.markInvalid(SOURCE, USER_ID, "used-token", "业务系统返回 401（令牌失效）");
        verify(tokenMapper, never()).update(any(), any());
    }

    @Test
    void adminRevokeMarksInvalidAndListNeverExposesCiphertext() {
        UserToken row = token(USER_ID, "enc:v1:key:ciphertext", UserToken.STATUS_ACTIVE);
        row.setBackendUsername("zhang");
        when(tokenMapper.selectOne(any())).thenReturn(row);
        when(tokenMapper.selectCount(any())).thenReturn(1L);
        when(tokenMapper.selectList(any())).thenReturn(List.of(row));

        assertThat(service.revoke(SOURCE, USER_ID)).isTrue();
        verify(tokenMapper).update(eq(null), any());

        io.github.renhaowan.platform.common.PageResult<UserTokenService.BindingView> page =
                service.page(null, null, io.github.renhaowan.platform.common.PageQuery.of(1, 10), null, null);
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).hasSize(1);
        UserTokenService.BindingView view = page.items().get(0);
        assertThat(view.sourceKey()).isEqualTo(SOURCE);
        assertThat(view.userId()).isEqualTo(USER_ID);
        assertThat(view.platformUsername()).isEqualTo("staff01");
        assertThat(view.backendUsername()).isEqualTo("zhang");
        assertThat(view.status()).isEqualTo(UserToken.STATUS_ACTIVE);
        assertThat(view.toString()).doesNotContain("ciphertext").doesNotContain("enc:v1");

        when(tokenMapper.selectOne(any())).thenReturn(null);
        assertThat(service.revoke(SOURCE, 999L)).isFalse();
    }

    private SourceConnectionService.ResolvedCredential oauthCredential() {
        return new SourceConnectionService.ResolvedCredential(OAuthClientConfig.STRATEGY_TYPE,
                Map.of(OAuthClientConfig.CONFIG_AUTHORIZE_URL, "https://iot.example.com/oauth/authorize",
                        OAuthClientConfig.CONFIG_TOKEN_URL, "https://iot.example.com/oauth/token",
                        OAuthClientConfig.CONFIG_CLIENT_ID, "iot-client",
                        OAuthClientConfig.CONFIG_SCOPE, "openid profile"),
                Map.of(OAuthClientConfig.CONFIG_CLIENT_SECRET, "client-secret"));
    }

    private UserTokenOAuthState oauthState(Long bindCodeId) {
        UserTokenOAuthState row = new UserTokenOAuthState();
        row.setId(11L);
        row.setStateHash(UserTokenServiceImpl.sha256("state-1"));
        row.setBindCodeId(bindCodeId);
        row.setSourceKey(SOURCE);
        row.setUserId(USER_ID);
        row.setExpiresAt(LocalDateTime.now(CLOCK).plusMinutes(5));
        row.setCreatedAt(LocalDateTime.now(CLOCK).minusSeconds(1));
        return row;
    }

    private UserTokenBindCode bindCode(String code, LocalDateTime expiresAt) {
        UserTokenBindCode row = new UserTokenBindCode();
        row.setId(7L);
        row.setCodeHash(UserTokenServiceImpl.sha256(code));
        row.setSourceKey(SOURCE);
        row.setUserId(USER_ID);
        row.setExpiresAt(expiresAt);
        row.setCreatedAt(expiresAt.minusMinutes(5));
        return row;
    }

    private UserToken token(long userId, String cipher, String status) {
        UserToken row = new UserToken();
        row.setId(3L);
        row.setSourceKey(SOURCE);
        row.setUserId(userId);
        row.setTokenCiphertext(cipher);
        row.setStatus(status);
        return row;
    }
}
