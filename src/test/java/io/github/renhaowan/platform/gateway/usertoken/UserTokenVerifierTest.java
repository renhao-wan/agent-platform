package io.github.renhaowan.platform.gateway.usertoken;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.ForwardProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UserTokenVerifierTest {

    private WireMockServer server;
    private UserTokenVerifier verifier;

    @BeforeEach
    void setUp() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
        verifier = new UserTokenVerifier(new ForwardProperties());
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    private SourceConnection connection(String header, String prefix) {
        SourceConnection connection = SourceConnection.defaultFor("iot");
        connection.setUserTokenVerifyUrl("http://localhost:" + server.port() + "/api/me");
        connection.setUserTokenUsernameJsonPath("data.username");
        connection.setUserTokenHeaderName(header);
        connection.setUserTokenPrefix(prefix);
        return connection;
    }

    @Test
    void verifiesTokenAndReadsBackendUsername() {
        server.stubFor(get(urlEqualTo("/api/me"))
                .withHeader("Authorization", equalTo("Bearer personal-token"))
                .willReturn(aResponse().withStatus(200)
                        .withBody("{\"data\":{\"username\":\"zhang.san\"}}")));

        String username = verifier.verify(connection("Authorization", "Bearer "), "personal-token");

        assertThat(username).isEqualTo("zhang.san");
        server.verify(getRequestedFor(urlEqualTo("/api/me"))
                .withHeader("Authorization", equalTo("Bearer personal-token")));
    }

    @Test
    void supportsCustomHeaderAndRawPrefix() {
        server.stubFor(get(urlEqualTo("/api/me"))
                .withHeader("X-Token", equalTo("personal-token"))
                .willReturn(aResponse().withStatus(200)
                        .withBody("{\"data\":{\"username\":\"li.si\"}}")));

        assertThat(verifier.verify(connection("X-Token", ""), "personal-token")).isEqualTo("li.si");
    }

    @Test
    void unauthorizedAndForbiddenAreReportedAsInvalidToken() {
        server.stubFor(get(urlEqualTo("/api/me")).willReturn(aResponse().withStatus(401)));
        assertThatThrownBy(() -> verifier.verify(connection("Authorization", "Bearer "), "bad-token"))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessageContaining("个人令牌无效或已过期")
                .hasMessageNotContaining("bad-token")
                .hasMessageNotContaining("localhost");

        server.stubFor(get(urlEqualTo("/api/me")).willReturn(aResponse().withStatus(403)));
        assertThatThrownBy(() -> verifier.verify(connection("Authorization", "Bearer "), "bad-token"))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessageContaining("个人令牌无效或已过期");
    }

    @Test
    void serverErrorAndMissingUsernameFailWithoutLeakingDetails() {
        server.stubFor(get(urlEqualTo("/api/me")).willReturn(aResponse().withStatus(500)));
        assertThatThrownBy(() -> verifier.verify(connection("Authorization", "Bearer "), "tok"))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessageContaining("无法校验个人令牌")
                .hasMessageNotContaining("localhost")
                .hasMessageNotContaining("tok");

        server.stubFor(get(urlEqualTo("/api/me")).willReturn(aResponse().withStatus(200)
                .withBody("{\"data\":{}}")));
        assertThatThrownBy(() -> verifier.verify(connection("Authorization", "Bearer "), "tok"))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessageContaining("校验失败")
                .hasMessageNotContaining("data.username");
    }

    @Test
    void incompleteSourceConfigFailsClosed() {
        SourceConnection missing = connection("Authorization", "Bearer ");
        missing.setUserTokenVerifyUrl(null);
        assertThatThrownBy(() -> verifier.verify(missing, "tok"))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessageContaining("绑定配置不完整");

        SourceConnection missingPath = connection("Authorization", "Bearer ");
        missingPath.setUserTokenUsernameJsonPath(" ");
        assertThatThrownBy(() -> verifier.verify(missingPath, "tok"))
                .isInstanceOf(UserTokenVerificationException.class)
                .hasMessageContaining("绑定配置不完整");
    }
}
