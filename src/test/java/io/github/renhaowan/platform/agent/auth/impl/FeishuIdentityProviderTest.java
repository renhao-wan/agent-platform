package io.github.renhaowan.platform.agent.auth.impl;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.renhaowan.platform.agent.auth.IdentityCredentials;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 飞书身份提供方：OAuth code 先换 user_access_token，再带它调 user_info 取 open_id
 * （WireMock 模拟飞书 Open API），配置缺失或上游出错一律不放行。
 */
class FeishuIdentityProviderTest {

    private WireMockServer feishu;
    private String baseUrl;

    @BeforeEach
    void start() {
        feishu = new WireMockServer(options().dynamicPort());
        feishu.start();
        baseUrl = "http://localhost:" + feishu.port();
    }

    @AfterEach
    void stop() {
        feishu.stop();
    }

    private FeishuIdentityProvider provider() {
        return new FeishuIdentityProvider(baseUrl, "app-id", "app-secret", 2000, 2000);
    }

    private static IdentityCredentials request(String code) {
        return new IdentityCredentials(null, null, code);
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder okJson(String body) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(body);
    }

    private void stubHappyPath() {
        feishu.stubFor(post(urlEqualTo("/open-apis/auth/v3/app_access_token/internal"))
                .willReturn(okJson("{\"code\":0,\"app_access_token\":\"app-token\",\"expire\":7200}")));
        feishu.stubFor(post(urlEqualTo("/open-apis/authen/v1/oidc/access_token"))
                .willReturn(okJson("{\"code\":0,\"data\":{\"access_token\":\"u-user-token\",\"expires_in\":7200}}")));
        feishu.stubFor(get(urlEqualTo("/open-apis/authen/v1/user_info"))
                .willReturn(okJson("{\"code\":0,\"msg\":\"success\",\"data\":{\"open_id\":\"ou_resolved\"}}")));
    }

    @Test
    void authorizationCodeIsExchangedForServerVerifiedOpenId() {
        stubHappyPath();

        assertThat(provider().verify(request("auth-code-1"))).contains("ou_resolved");

        feishu.verify(postRequestedFor(urlEqualTo("/open-apis/auth/v3/app_access_token/internal"))
                .withRequestBody(equalToJson("{\"app_id\":\"app-id\",\"app_secret\":\"app-secret\"}")));
        feishu.verify(postRequestedFor(urlEqualTo("/open-apis/authen/v1/oidc/access_token"))
                .withHeader("Authorization", containing("Bearer app-token"))
                .withRequestBody(equalToJson("{\"grant_type\":\"authorization_code\",\"code\":\"auth-code-1\"}")));
        feishu.verify(getRequestedFor(urlEqualTo("/open-apis/authen/v1/user_info"))
                .withHeader("Authorization", containing("Bearer u-user-token")));
    }

    @Test
    void feishuErrorResponseIsRejected() {
        stubHappyPath();
        feishu.stubFor(post(urlEqualTo("/open-apis/authen/v1/oidc/access_token"))
                .willReturn(okJson("{\"code\":20003,\"msg\":\"invalid code\"}")));

        assertThat(provider().verify(request("expired-code"))).isEmpty();
        feishu.verify(0, getRequestedFor(urlEqualTo("/open-apis/authen/v1/user_info")));
    }

    @Test
    void missingUserAccessTokenIsRejectedWithoutQueryingUserInfo() {
        stubHappyPath();
        feishu.stubFor(post(urlEqualTo("/open-apis/authen/v1/oidc/access_token"))
                .willReturn(okJson("{\"code\":0,\"data\":{}}")));

        assertThat(provider().verify(request("auth-code-1"))).isEmpty();
        feishu.verify(0, getRequestedFor(urlEqualTo("/open-apis/authen/v1/user_info")));
    }

    @Test
    void userInfoErrorIsRejected() {
        stubHappyPath();
        feishu.stubFor(get(urlEqualTo("/open-apis/authen/v1/user_info"))
                .willReturn(okJson("{\"code\":20005,\"msg\":\"invalid user_access_token\"}")));

        assertThat(provider().verify(request("auth-code-1"))).isEmpty();
    }

    @Test
    void missingOpenIdInUserInfoIsRejected() {
        stubHappyPath();
        feishu.stubFor(get(urlEqualTo("/open-apis/authen/v1/user_info"))
                .willReturn(okJson("{\"code\":0,\"data\":{}}")));

        assertThat(provider().verify(request("auth-code-1"))).isEmpty();
    }

    @Test
    void appAccessTokenIsCachedBetweenVerifications() {
        stubHappyPath();
        FeishuIdentityProvider provider = provider();

        assertThat(provider.verify(request("auth-code-1"))).contains("ou_resolved");
        assertThat(provider.verify(request("auth-code-2"))).contains("ou_resolved");

        feishu.verify(1, postRequestedFor(urlEqualTo("/open-apis/auth/v3/app_access_token/internal")));
        feishu.verify(2, postRequestedFor(urlEqualTo("/open-apis/authen/v1/oidc/access_token")));
    }

    @Test
    void missingAppCredentialsNeverCallFeishuOrTrustCallerInput() {
        FeishuIdentityProvider unconfigured = new FeishuIdentityProvider(baseUrl, "", "", 2000, 2000);

        assertThat(unconfigured.verify(request("any-code"))).isEmpty();
        feishu.verify(0, postRequestedFor(urlEqualTo("/open-apis/auth/v3/app_access_token/internal")));
    }

    @Test
    void blankCodeIsRejectedWithoutCallingFeishu() {
        assertThat(provider().verify(request(" "))).isEmpty();
        feishu.verify(0, postRequestedFor(urlEqualTo("/open-apis/auth/v3/app_access_token/internal")));
    }

    @Test
    void resolveDisplayNameReadsUserNameViaTenantToken() {
        feishu.stubFor(post(urlEqualTo("/open-apis/auth/v3/app_access_token/internal"))
                .willReturn(okJson("{\"code\":0,\"app_access_token\":\"app-token\","
                        + "\"tenant_access_token\":\"tenant-token\",\"expire\":7200}")));
        feishu.stubFor(get(urlEqualTo("/open-apis/contact/v3/users/ou_resolved?user_id_type=open_id"))
                .willReturn(okJson("{\"code\":0,\"data\":{\"user\":{\"name\":\"张三\"}}}")));

        assertThat(provider().resolveDisplayName("ou_resolved")).contains("张三");

        feishu.verify(getRequestedFor(
                        urlEqualTo("/open-apis/contact/v3/users/ou_resolved?user_id_type=open_id"))
                .withHeader("Authorization", containing("Bearer tenant-token")));
    }

    @Test
    void resolveDisplayNameFallsBackToEmptyOnErrorOrMissingPermission() {
        feishu.stubFor(post(urlEqualTo("/open-apis/auth/v3/app_access_token/internal"))
                .willReturn(okJson("{\"code\":0,\"app_access_token\":\"app-token\","
                        + "\"tenant_access_token\":\"tenant-token\",\"expire\":7200}")));
        feishu.stubFor(get(urlEqualTo("/open-apis/contact/v3/users/ou_x?user_id_type=open_id"))
                .willReturn(okJson("{\"code\":99991672,\"msg\":\"no permission\"}")));

        assertThat(provider().resolveDisplayName("ou_x")).isEmpty();
        assertThat(provider().resolveDisplayName(" ")).isEmpty();
        assertThat(new FeishuIdentityProvider(baseUrl, "", "", 2000, 2000)
                .resolveDisplayName("ou_x")).isEmpty();
    }
}
