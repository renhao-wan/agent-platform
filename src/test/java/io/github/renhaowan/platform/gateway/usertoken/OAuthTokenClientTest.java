package io.github.renhaowan.platform.gateway.usertoken;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.renhaowan.platform.gateway.forward.ForwardProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** OAuth 令牌端点调用：表单字段、令牌解析与不泄露敏感信息的失败文案。 */
class OAuthTokenClientTest {

    private static WireMockServer server;
    private OAuthTokenClient client;

    @BeforeAll
    static void startServer() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
    }

    @AfterAll
    static void stopServer() {
        server.stop();
    }

    @BeforeEach
    void setUp() {
        server.resetAll();
        client = new OAuthTokenClient(new ForwardProperties());
    }

    private OAuthClientConfig config() {
        return new OAuthClientConfig(
                "http://localhost:" + server.port() + "/oauth/authorize",
                "http://localhost:" + server.port() + "/oauth/token",
                "iot-client", "super-secret", "openid");
    }

    @Test
    void exchangePostsAuthorizationCodeFormAndParsesTokens() {
        server.stubFor(post(urlEqualTo("/oauth/token"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"access_token\":\"access-1\",\"refresh_token\":\"refresh-1\"}")));

        OAuthTokenClient.TokenResponse response = client.exchange(config(), "auth code",
                "https://platform.example.com/api/v1/user-tokens/oauth/callback", "iot");

        assertThat(response.accessToken()).isEqualTo("access-1");
        assertThat(response.refreshToken()).isEqualTo("refresh-1");
        server.verify(postRequestedFor(urlEqualTo("/oauth/token"))
                .withHeader("Content-Type", containing("application/x-www-form-urlencoded"))
                .withRequestBody(containing("grant_type=authorization_code"))
                .withRequestBody(containing("code=auth+code"))
                .withRequestBody(containing(
                        "redirect_uri=https%3A%2F%2Fplatform.example.com%2Fapi%2Fv1%2Fuser-tokens%2Foauth%2Fcallback"))
                .withRequestBody(containing("client_id=iot-client"))
                .withRequestBody(containing("client_secret=super-secret")));
    }

    @Test
    void missingRefreshTokenIsAllowed() {
        server.stubFor(post(urlEqualTo("/oauth/token"))
                .willReturn(aResponse().withStatus(200)
                        .withBody("{\"access_token\":\"access-only\"}")));

        OAuthTokenClient.TokenResponse response = client.exchange(config(), "code", "https://p/cb", "iot");

        assertThat(response.accessToken()).isEqualTo("access-only");
        assertThat(response.refreshToken()).isNull();
    }

    @Test
    void non2xxResponseReturnsGenericMessageWithoutLeakingSecrets() {
        server.stubFor(post(urlEqualTo("/oauth/token"))
                .willReturn(aResponse().withStatus(400)
                        .withBody("{\"error\":\"invalid_grant\",\"detail\":\"super-secret auth-code\"}")));

        assertThatThrownBy(() -> client.exchange(config(), "auth-code", "https://p/cb", "iot"))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessage("授权换取令牌失败，请稍后重试")
                .hasMessageNotContaining("super-secret")
                .hasMessageNotContaining("auth-code")
                .hasMessageNotContaining("localhost");
    }

    @Test
    void responseWithoutAccessTokenIsRejected() {
        server.stubFor(post(urlEqualTo("/oauth/token"))
                .willReturn(aResponse().withStatus(200).withBody("{\"token_type\":\"bearer\"}")));

        assertThatThrownBy(() -> client.exchange(config(), "code", "https://p/cb", "iot"))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessage("授权响应缺少令牌，请联系管理员");
    }

    @Test
    void networkFailureReturnsGenericMessage() {
        ForwardProperties properties = new ForwardProperties();
        properties.setConnectTimeoutMs(200);
        properties.setReadTimeoutMs(200);
        OAuthTokenClient failing = new OAuthTokenClient(properties);

        assertThatThrownBy(() -> failing.exchange(
                new OAuthClientConfig("http://localhost:1/authorize", "http://localhost:1/token",
                        "iot-client", "super-secret", null),
                "code", "https://p/cb", "iot"))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessage("无法连接授权服务，请稍后重试")
                .hasMessageNotContaining("super-secret");
    }
}
