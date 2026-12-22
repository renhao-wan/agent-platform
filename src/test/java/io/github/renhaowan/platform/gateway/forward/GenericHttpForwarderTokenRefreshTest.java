package io.github.renhaowan.platform.gateway.forward;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategyRegistry;
import io.github.renhaowan.platform.gateway.forward.auth.DynamicTokenCache;
import io.github.renhaowan.platform.gateway.forward.auth.FormLoginTokenAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.NoneAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.StaticHeaderAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentity;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 转发器编排 401 刷新重试：仅 401 刷新一次并重发同一请求体；403 不刷新；刷新失败/二次 401 fail-closed。 */
class GenericHttpForwarderTokenRefreshTest {

    private WireMockServer server;
    private int port;
    private SourceConnectionService connectionService;
    private GenericHttpForwarder forwarder;

    @BeforeEach
    void setUp() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
        port = server.port();
        connectionService = mock(SourceConnectionService.class);
        SourceConnection connection = new SourceConnection();
        connection.setSourceKey("booking");
        connection.setIdentityMode(SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT);
        connection.setOnBehalfHeaderName(SourceConnectionService.DEFAULT_ON_BEHALF_HEADER);
        when(connectionService.findConnection("booking")).thenReturn(Optional.of(connection));
        when(connectionService.resolveCredential(eq("booking"), eq(SourceConnectionService.PURPOSE_INVOKE)))
                .thenReturn(Optional.of(new SourceConnectionService.ResolvedCredential(
                        FormLoginTokenAuthStrategy.TYPE, publicConfig(), Map.of("password", "s3cret"))));
        DynamicTokenCache cache = new DynamicTokenCache();
        forwarder = new GenericHttpForwarder(new ForwardProperties(),
                new AuthStrategyRegistry(List.of(
                        new NoneAuthStrategy(),
                        new StaticHeaderAuthStrategy(),
                        new FormLoginTokenAuthStrategy(new ForwardProperties(), cache))),
                connectionService, mock(UserTokenService.class));
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private Map<String, String> publicConfig() {
        Map<String, String> config = new LinkedHashMap<>();
        config.put(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL, url("/login"));
        config.put(FormLoginTokenAuthStrategy.CONFIG_USERNAME, "alice");
        config.put(FormLoginTokenAuthStrategy.CONFIG_TOKEN_JSON_PATH, "data.accessToken");
        config.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL, url("/refresh"));
        config.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_JSON_PATH, "data.refreshToken");
        config.put(FormLoginTokenAuthStrategy.CONFIG_TOKEN_TTL_SECONDS, "3600");
        config.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_AHEAD_SECONDS, "60");
        return config;
    }

    private void stubLogin() {
        server.stubFor(post(urlEqualTo("/login")).willReturn(aResponse().withStatus(200)
                .withBody("{\"data\":{\"accessToken\":\"tok-old\",\"refreshToken\":\"ref-1\"}}")));
    }

    private void stubRefresh(String newToken) {
        server.stubFor(post(urlEqualTo("/refresh"))
                .withRequestBody(equalToJson("{\"refreshToken\":\"ref-1\"}"))
                .willReturn(aResponse().withStatus(200)
                        .withBody("{\"data\":{\"accessToken\":\"" + newToken
                                + "\",\"refreshToken\":\"ref-2\"}}")));
    }

    private void stubBackend(String token, int status, String body) {
        server.stubFor(post(urlEqualTo("/api/items"))
                .withHeader("Authorization", equalTo("Bearer " + token))
                .willReturn(aResponse().withStatus(status).withBody(body)));
    }

    private ToolDefinition tool() {
        ToolDefinition tool = new ToolDefinition();
        tool.setSourceKey("booking");
        tool.setHttpMethod("POST");
        tool.setUrlTemplate(url("/api/items"));
        return tool;
    }

    private ObjectNode args() throws Exception {
        return (ObjectNode) new ObjectMapper().readTree("{\"roomId\":1}");
    }

    @Test
    void unauthorizedTriggersRefreshAndRetriesSameRequestBody() throws Exception {
        stubLogin();
        stubRefresh("tok-new");
        stubBackend("tok-old", 401, "{\"message\":\"expired\"}");
        stubBackend("tok-new", 200, "{\"ok\":true}");

        GenericHttpForwarder.ForwardResult result = forwarder.forward(tool(), args(), OutboundIdentity.sharedServiceAccount(null));

        assertThat(result.success()).isTrue();
        assertThat(result.body()).contains("\"ok\":true");
        server.verify(1, postRequestedFor(urlEqualTo("/login")));
        server.verify(1, postRequestedFor(urlEqualTo("/refresh")));
        server.verify(1, postRequestedFor(urlEqualTo("/api/items"))
                .withHeader("Authorization", equalTo("Bearer tok-old"))
                .withRequestBody(equalToJson("{\"roomId\":1}")));
        server.verify(1, postRequestedFor(urlEqualTo("/api/items"))
                .withHeader("Authorization", equalTo("Bearer tok-new"))
                .withRequestBody(equalToJson("{\"roomId\":1}")));
    }

    @Test
    void forbiddenDoesNotTriggerRefresh() throws Exception {
        stubLogin();
        stubBackend("tok-old", 403, "{\"message\":\"forbidden\"}");

        GenericHttpForwarder.ForwardResult result = forwarder.forward(tool(), args(), OutboundIdentity.sharedServiceAccount(null));

        assertThat(result.success()).isFalse();
        assertThat(result.status()).isEqualTo(403);
        assertThat(result.error()).contains("403");
        server.verify(1, postRequestedFor(urlEqualTo("/api/items")));
        server.verify(1, postRequestedFor(urlEqualTo("/login")));
        server.verify(0, postRequestedFor(urlEqualTo("/refresh")));
    }

    @Test
    void secondUnauthorizedAfterRefreshFailsClosedWithoutThirdAttempt() throws Exception {
        stubLogin();
        stubRefresh("tok-new");
        stubBackend("tok-old", 401, "{\"message\":\"expired\"}");
        stubBackend("tok-new", 401, "{\"message\":\"still expired\"}");

        GenericHttpForwarder.ForwardResult result = forwarder.forward(tool(), args(), OutboundIdentity.sharedServiceAccount(null));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("系统 booking 的连接凭证不可用").contains("联系管理员")
                .doesNotContain("tok-old").doesNotContain("tok-new").doesNotContain("/refresh");
        server.verify(1, postRequestedFor(urlEqualTo("/refresh")));
        server.verify(1, postRequestedFor(urlEqualTo("/api/items"))
                .withHeader("Authorization", equalTo("Bearer tok-old")));
        server.verify(1, postRequestedFor(urlEqualTo("/api/items"))
                .withHeader("Authorization", equalTo("Bearer tok-new")));
    }

    @Test
    void refreshFailureFailsClosedWithoutRetryingBusinessRequest() throws Exception {
        stubLogin();
        server.stubFor(post(urlEqualTo("/refresh")).willReturn(aResponse().withStatus(401)));
        stubBackend("tok-old", 401, "{\"message\":\"expired\"}");

        GenericHttpForwarder.ForwardResult result = forwarder.forward(tool(), args(), OutboundIdentity.sharedServiceAccount(null));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("连接凭证不可用").contains("联系管理员")
                .doesNotContain("ref-1").doesNotContain("tok-old");
        server.verify(1, postRequestedFor(urlEqualTo("/api/items")));
        server.verify(1, postRequestedFor(urlEqualTo("/refresh")));
    }

    @Test
    void nonRefreshableStrategyUnauthorizedIsNotRefreshedOrRetried() throws Exception {
        when(connectionService.resolveCredential(eq("booking"), eq(SourceConnectionService.PURPOSE_INVOKE)))
                .thenReturn(Optional.of(new SourceConnectionService.ResolvedCredential(
                        StaticHeaderAuthStrategy.TYPE,
                        Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key"),
                        Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, "static-key"))));
        server.stubFor(post(urlEqualTo("/api/items")).willReturn(aResponse().withStatus(401)));

        GenericHttpForwarder.ForwardResult result = forwarder.forward(tool(), args(), OutboundIdentity.sharedServiceAccount(null));

        assertThat(result.success()).isFalse();
        assertThat(result.status()).isEqualTo(401);
        assertThat(result.error()).contains("401");
        server.verify(1, postRequestedFor(urlEqualTo("/api/items")));
        server.verify(0, postRequestedFor(urlEqualTo("/login")));
    }
}
