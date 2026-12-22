package io.github.renhaowan.platform.gateway.forward;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategyRegistry;
import io.github.renhaowan.platform.gateway.forward.auth.NoneAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.PerUserTokenAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.StaticHeaderAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentity;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 每用户令牌转发：用当前用户令牌替代来源连接凭证；401 标记失效、403 不标记；绝不回退连接凭证。 */
class GenericHttpForwarderUserTokenTest {

    private WireMockServer server;
    private SourceConnectionService connectionService;
    private UserTokenService userTokenService;
    private GenericHttpForwarder forwarder;
    private SourceConnection connection;

    @BeforeEach
    void setUp() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
        connectionService = mock(SourceConnectionService.class);
        userTokenService = mock(UserTokenService.class);
        connection = SourceConnection.defaultFor("booking");
        connection.setIdentityMode(SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        when(connectionService.findConnection("booking")).thenReturn(Optional.of(connection));
        forwarder = new GenericHttpForwarder(new ForwardProperties(),
                new AuthStrategyRegistry(List.of(new PerUserTokenAuthStrategy(), new NoneAuthStrategy(),
                        new StaticHeaderAuthStrategy())),
                connectionService, userTokenService);
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    private ToolDefinition tool() {
        ToolDefinition tool = new ToolDefinition();
        tool.setSourceKey("booking");
        tool.setHttpMethod("GET");
        tool.setUrlTemplate("http://localhost:" + server.port() + "/api/me");
        return tool;
    }

    @Test
    void sendsUsersOwnTokenInsteadOfConnectionCredentialWithoutOnBehalfHeader() throws Exception {
        when(userTokenService.resolveForInvocation("booking", 42L))
                .thenReturn(UserTokenService.Resolution.active("user-token-42", "zhang"));
        server.stubFor(get(urlEqualTo("/api/me"))
                .withHeader("Authorization", equalTo("Bearer user-token-42"))
                .willReturn(aResponse().withStatus(200).withBody("{\"ok\":true}")));

        GenericHttpForwarder.ForwardResult result =
                forwarder.forward(tool(), new ObjectMapper().readTree("{}"),
                        new OutboundIdentity(OutboundIdentityMode.PER_USER_TOKEN, "emp-42", 42L));

        assertThat(result.success()).isTrue();
        assertThat(result.body()).contains("\"ok\":true");
        verify(connectionService, never()).resolveCredential(anyString(), anyString());
        server.verify(getRequestedFor(urlEqualTo("/api/me"))
                .withHeader("X-On-Behalf-Of-User", absent()));
    }

    @Test
    void usesConfiguredHeaderNameAndRawPrefix() throws Exception {
        connection.setUserTokenHeaderName("X-Token");
        connection.setUserTokenPrefix("");
        when(userTokenService.resolveForInvocation("booking", 42L))
                .thenReturn(UserTokenService.Resolution.active("raw-token", "zhang"));
        server.stubFor(get(urlEqualTo("/api/me"))
                .withHeader("X-Token", equalTo("raw-token"))
                .willReturn(aResponse().withStatus(200).withBody("{\"ok\":true}")));

        GenericHttpForwarder.ForwardResult result =
                forwarder.forward(tool(), new ObjectMapper().readTree("{}"),
                        OutboundIdentity.perUserToken(42L));

        assertThat(result.success()).isTrue();
        server.verify(getRequestedFor(urlEqualTo("/api/me")).withHeader("X-Token", equalTo("raw-token")));
    }

    @Test
    void missingTokenFailsClosedWithBindHintAndNoRequest() throws Exception {
        when(userTokenService.resolveForInvocation("booking", 42L))
                .thenReturn(UserTokenService.Resolution.missing());

        GenericHttpForwarder.ForwardResult result =
                forwarder.forward(tool(), new ObjectMapper().readTree("{}"),
                        OutboundIdentity.perUserToken(42L));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("你还没有绑定系统 booking 的个人令牌")
                .contains("/bind booking").doesNotContain("expired-token");
        verify(connectionService, never()).resolveCredential(anyString(), anyString());
        server.verify(0, getRequestedFor(urlEqualTo("/api/me")));
    }

    @Test
    void invalidTokenFailsClosedWithoutFallbackAndNoRequest() throws Exception {
        when(userTokenService.resolveForInvocation("booking", 42L))
                .thenReturn(UserTokenService.Resolution.invalid("业务系统返回 401"));

        GenericHttpForwarder.ForwardResult result =
                forwarder.forward(tool(), new ObjectMapper().readTree("{}"),
                        OutboundIdentity.perUserToken(42L));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).isEqualTo("你的 booking 个人令牌已失效，请重新绑定");
        verify(connectionService, never()).resolveCredential(anyString(), anyString());
        server.verify(0, getRequestedFor(urlEqualTo("/api/me")));
    }

    @Test
    void unauthorizedMarksTokenInvalidAndDoesNotRetryOrFallback() throws Exception {
        when(userTokenService.resolveForInvocation("booking", 42L))
                .thenReturn(UserTokenService.Resolution.active("expired-token", "zhang"));
        server.stubFor(get(urlEqualTo("/api/me")).willReturn(aResponse().withStatus(401)));

        GenericHttpForwarder.ForwardResult result =
                forwarder.forward(tool(), new ObjectMapper().readTree("{}"),
                        OutboundIdentity.perUserToken(42L));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).isEqualTo("你的 booking 个人令牌已失效，请重新绑定")
                .doesNotContain("expired-token");
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(userTokenService).markInvalid(org.mockito.ArgumentMatchers.eq("booking"),
                org.mockito.ArgumentMatchers.eq(42L), org.mockito.ArgumentMatchers.eq("expired-token"),
                reason.capture());
        assertThat(reason.getValue()).contains("401");
        verify(connectionService, never()).resolveCredential(anyString(), anyString());
        server.verify(1, getRequestedFor(urlEqualTo("/api/me")));
    }

    @Test
    void forbiddenIsPermissionErrorAndDoesNotMarkTokenInvalid() throws Exception {
        when(userTokenService.resolveForInvocation("booking", 42L))
                .thenReturn(UserTokenService.Resolution.active("valid-token", "zhang"));
        server.stubFor(get(urlEqualTo("/api/me"))
                .willReturn(aResponse().withStatus(403).withBody("{\"message\":\"forbidden\"}")));

        GenericHttpForwarder.ForwardResult result =
                forwarder.forward(tool(), new ObjectMapper().readTree("{}"),
                        OutboundIdentity.perUserToken(42L));

        assertThat(result.success()).isFalse();
        assertThat(result.status()).isEqualTo(403);
        assertThat(result.error()).contains("权限不足").contains("403");
        verify(userTokenService, never()).markInvalid(anyString(), any(), anyString(), anyString());
        server.verify(1, getRequestedFor(urlEqualTo("/api/me")));
    }
}
