package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.AuthService;
import io.github.renhaowan.platform.agent.auth.ExchangeRequest;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import io.github.renhaowan.platform.agent.auth.IdentityProviderRegistry;
import io.github.renhaowan.platform.agent.auth.InvalidCredentialsException;
import io.github.renhaowan.platform.agent.auth.JwtService;
import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserIdentityService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 身份交换的信任边界：先验 api_client 凭证，再验外部身份，再查绑定，最后确认账号启用；
 * 任一环节不通过都是 401，绝不裸信传入的 open_id。
 */
@ExtendWith(MockitoExtension.class)
class AuthExchangeTest {

    private static final String SECRET = "unit-test-secret-0123456789abcdef0123456789abcdef";

    @Mock
    private RbacService rbacService;
    @Mock
    private ApiClientService apiClientService;
    @Mock
    private UserIdentityService userIdentityService;
    @Mock
    private IdentityProvider feishuProvider;
    @Mock
    private IdentityProvider localProvider;

    private final JwtService jwtService = new JwtService(SECRET);
    private AuthServiceImpl service;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(feishuProvider.provider()).thenReturn("feishu");
        org.mockito.Mockito.lenient().when(localProvider.provider()).thenReturn("platform");
        IdentityProviderRegistry registry = new IdentityProviderRegistry(List.of(feishuProvider, localProvider));
        service = new AuthServiceImpl(jwtService, rbacService, apiClientService,
                userIdentityService, registry);
    }

    private ExchangeRequest request() {
        return new ExchangeRequest("feishu", null, null, "oauth-code", "feishu-app", "client-secret");
    }

    @Test
    void disabledCallerGetsCallerDisabledExceptionNotCredentialError() {
        when(apiClientService.authenticate("feishu-app", "client-secret"))
                .thenThrow(new io.github.renhaowan.platform.agent.auth.CallerDisabledException("feishu-app"));

        assertThatThrownBy(() -> service.exchange(request()))
                .isInstanceOf(io.github.renhaowan.platform.agent.auth.CallerDisabledException.class);
        verify(feishuProvider, never()).verify(any());
    }

    @Test
    void invalidClientCredentialsAreRejectedBeforeTouchingProvider() {
        when(apiClientService.authenticate("feishu-app", "client-secret")).thenReturn(false);

        assertThatThrownBy(() -> service.exchange(request()))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessageContaining("客户端凭证无效");
        verify(feishuProvider, never()).verify(any());
    }

    @Test
    void unverifiableExternalIdentityIsRejected() {
        when(apiClientService.authenticate("feishu-app", "client-secret")).thenReturn(true);
        when(feishuProvider.verify(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.exchange(request()))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessageContaining("外部身份验证失败");
        verify(userIdentityService, never()).findUserId(any(), any());
    }

    @Test
    void localLoginUsesUnifiedProviderPipelineAndIdentityLookup() {
        when(localProvider.verify(any())).thenReturn(Optional.of("admin"));
        when(userIdentityService.findUserId("platform", "admin")).thenReturn(Optional.of(1L));
        when(rbacService.loadPrincipal(1L)).thenReturn(Optional.of(
                UserPrincipal.platformOnly(1L, "admin", Set.of("ADMIN"), Set.of("*"))));

        AuthService.LoginResult result = service.login("admin", "admin123");

        JwtService.TokenClaims claims = jwtService.parse(result.token());
        assertThat(claims.uid()).isEqualTo(1L);
        assertThat(claims.clientId()).isEqualTo("console");
        assertThat(result.platformRoles()).containsExactly("ADMIN");
        assertThat(result.platformPermissions()).containsExactly("*");
        assertThat(result.businessRoles()).isEmpty();
        assertThat(result.businessPermissions()).isEmpty();
        verify(localProvider).verify(any());
        verify(userIdentityService).findUserId("platform", "admin");
    }

    @Test
    void disabledLocalAccountIsRejectedAfterIdentityResolution() {
        when(localProvider.verify(any())).thenReturn(Optional.of("admin"));
        when(userIdentityService.findUserId("platform", "admin")).thenReturn(Optional.of(1L));
        when(rbacService.loadPrincipal(1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.login("admin", "admin123"))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessageContaining("账号已停用");
    }

    @Test
    void verifiedButUnboundIdentityIsRejectedWithBindingHint() {
        when(apiClientService.authenticate("feishu-app", "client-secret")).thenReturn(true);
        when(feishuProvider.verify(any())).thenReturn(Optional.of("ou_123"));
        when(userIdentityService.findUserId("feishu", "ou_123")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.exchange(request()))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessageContaining("联系管理员绑定");
    }

    @Test
    void boundButDisabledPlatformAccountIsRejected() {
        when(apiClientService.authenticate("feishu-app", "client-secret")).thenReturn(true);
        when(feishuProvider.verify(any())).thenReturn(Optional.of("ou_123"));
        when(userIdentityService.findUserId("feishu", "ou_123")).thenReturn(Optional.of(7L));
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.exchange(request()))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessageContaining("账号已停用");
    }

    @Test
    void successfulExchangeIssuesTokenForBoundUserAndRequestingCaller() {
        when(apiClientService.authenticate("feishu-app", "client-secret")).thenReturn(true);
        when(feishuProvider.verify(any())).thenReturn(Optional.of("ou_123"));
        when(userIdentityService.findUserId("feishu", "ou_123")).thenReturn(Optional.of(7L));
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                UserPrincipal.businessOnly(7L, "STAFF", Set.of("STAFF"), Set.of("booking:list"))));

        AuthService.ExchangeResult result = service.exchange(request());

        JwtService.TokenClaims claims = jwtService.parse(result.token());
        assertThat(claims.uid()).isEqualTo(7L);
        assertThat(claims.clientId()).isEqualTo("feishu-app");
        assertThat(result.platformRoles()).isEmpty();
        assertThat(result.businessRoles()).containsExactly("STAFF");
        assertThat(result.businessPermissions()).containsExactly("booking:list");
        assertThat(result.provider()).isEqualTo("feishu");
    }
}
