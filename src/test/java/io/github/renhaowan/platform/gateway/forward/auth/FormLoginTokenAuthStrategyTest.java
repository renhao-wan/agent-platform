package io.github.renhaowan.platform.gateway.forward.auth;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.renhaowan.platform.gateway.credential.SourceCredentialChangedEvent;
import io.github.renhaowan.platform.gateway.forward.ForwardProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FormLoginTokenAuthStrategyTest {

    private WireMockServer server;
    private int port;
    private MutableClock clock;
    private DynamicTokenCache cache;
    private FormLoginTokenAuthStrategy strategy;

    @BeforeEach
    void setUp() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
        port = server.port();
        clock = new MutableClock(Instant.parse("2026-12-22T10:00:00Z"));
        cache = new DynamicTokenCache(clock);
        strategy = new FormLoginTokenAuthStrategy(new ForwardProperties(), cache);
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private Map<String, String> publicConfig(String... extra) {
        Map<String, String> config = new LinkedHashMap<>();
        config.put(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL, url("/login"));
        config.put(FormLoginTokenAuthStrategy.CONFIG_USERNAME, "alice");
        config.put(FormLoginTokenAuthStrategy.CONFIG_TOKEN_JSON_PATH, "data.accessToken");
        config.put(FormLoginTokenAuthStrategy.CONFIG_TOKEN_TTL_SECONDS, "3600");
        config.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_AHEAD_SECONDS, "60");
        for (int i = 0; i + 1 < extra.length; i += 2) {
            config.put(extra[i], extra[i + 1]);
        }
        return config;
    }

    private AuthContext context(Map<String, String> publicConfig) {
        return new AuthContext("booking", "invoke", FormLoginTokenAuthStrategy.TYPE, "GET",
                url("/api/items"), null, publicConfig, Map.of("password", "s3cret"));
    }

    private void stubLogin(String accessToken, String refreshToken) {
        String body = refreshToken == null
                ? "{\"data\":{\"accessToken\":\"" + accessToken + "\"}}"
                : "{\"data\":{\"accessToken\":\"" + accessToken + "\",\"refreshToken\":\""
                + refreshToken + "\"}}";
        server.stubFor(post(urlEqualTo("/login")).willReturn(aResponse()
                .withStatus(200).withHeader("Content-Type", "application/json").withBody(body)));
    }

    @Test
    void logsInOnceThenServesCachedToken() {
        stubLogin("tok-1", "ref-1");

        AuthResult first = strategy.apply(context(publicConfig()));

        assertThat(first.success()).isTrue();
        assertThat(first.headers()).containsEntry("Authorization", "Bearer tok-1");
        assertThat(strategy.supportsRefresh()).isTrue();
        server.verify(1, postRequestedFor(urlEqualTo("/login"))
                .withRequestBody(equalToJson("{\"username\":\"alice\",\"password\":\"s3cret\"}")));
        server.verify(postRequestedFor(urlEqualTo("/login"))
                .withHeader("Content-Type", containing("application/json")));

        AuthResult second = strategy.apply(context(publicConfig()));
        assertThat(second.headers()).containsEntry("Authorization", "Bearer tok-1");
        server.verify(1, postRequestedFor(urlEqualTo("/login")));
    }

    @Test
    void supportsFormUrlEncodedLoginAndCustomFieldNames() {
        Map<String, String> publicConfig = publicConfig(
                FormLoginTokenAuthStrategy.CONFIG_CONTENT_TYPE,
                FormLoginTokenAuthStrategy.CONTENT_TYPE_FORM,
                FormLoginTokenAuthStrategy.CONFIG_USERNAME_FIELD, "loginName",
                FormLoginTokenAuthStrategy.CONFIG_PASSWORD_FIELD, "pwd");
        AuthContext context = new AuthContext("booking", "invoke", FormLoginTokenAuthStrategy.TYPE, "GET",
                url("/api/items"), null, publicConfig, Map.of("password", "p@ss"));
        stubLogin("tok-form", null);

        AuthResult result = strategy.apply(context);

        assertThat(result.success()).isTrue();
        server.verify(postRequestedFor(urlEqualTo("/login"))
                .withHeader("Content-Type", containing("application/x-www-form-urlencoded"))
                .withRequestBody(equalTo("loginName=alice&pwd=p%40ss")));
    }

    @Test
    void supportsCustomTokenPrefixObjectRootPathAndNumericIndex() {
        Map<String, String> publicConfig = publicConfig(
                FormLoginTokenAuthStrategy.CONFIG_TOKEN_JSON_PATH, "$.tokens[0].value",
                FormLoginTokenAuthStrategy.CONFIG_TOKEN_PREFIX, "Token ");
        server.stubFor(post(urlEqualTo("/login")).willReturn(aResponse()
                .withStatus(200).withBody("{\"tokens\":[{\"value\":\"tok-x\"}]}")));

        AuthResult result = strategy.apply(context(publicConfig));

        assertThat(result.success()).isTrue();
        assertThat(result.headers()).containsEntry("Authorization", "Token tok-x");
    }

    @Test
    void loginHttpFailureFailsClosedWithoutLeakingSecrets() {
        server.stubFor(post(urlEqualTo("/login")).willReturn(aResponse().withStatus(401)));

        AuthResult result = strategy.apply(context(publicConfig()));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("登录失败").doesNotContain("s3cret").doesNotContain("alice");
        assertThat(result.headers()).isEmpty();
    }

    @Test
    void loginResponseMissingTokenFieldFailsClosed() {
        server.stubFor(post(urlEqualTo("/login")).willReturn(aResponse()
                .withStatus(200).withBody("{\"data\":{}}")));

        AuthResult result = strategy.apply(context(publicConfig()));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("缺少令牌");
    }

    @Test
    void invalidOrIncompleteConfigFailsClosedBeforeCallingLogin() {
        Map<String, String> missingPassword = publicConfig();
        AuthContext context = new AuthContext("booking", "invoke", FormLoginTokenAuthStrategy.TYPE, "GET",
                url("/api/items"), null, missingPassword, Map.of());

        AuthResult result = strategy.apply(context);

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("配置不完整");
        server.verify(0, postRequestedFor(urlEqualTo("/login")));
    }

    @Test
    void normalizeConfigAppliesDefaultsAndRejectsInvalidFields() {
        Map<String, String> normalized = strategy.normalizePublicConfig(publicConfig(), "连接凭证");

        assertThat(normalized)
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_CONTENT_TYPE,
                        FormLoginTokenAuthStrategy.CONTENT_TYPE_JSON)
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_USERNAME_FIELD, "username")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_PASSWORD_FIELD, "password")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_TOKEN_TTL_SECONDS, "3600")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_REFRESH_AHEAD_SECONDS, "60")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_TOKEN_PREFIX, "Bearer ");
        assertThat(strategy.normalizeSecretConfig(Map.of("password", " p@ss "), "连接凭证"))
                .containsExactly(Map.entry("password", " p@ss "));
        assertThatThrownBy(() -> strategy.normalizePublicConfig(Map.of(), "连接凭证"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("loginUrl 不能为空");
        assertThatThrownBy(() -> strategy.normalizeSecretConfig(null, "连接凭证"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("password 不能为空");
        assertThat(strategy.normalizeCredentialConfig(publicConfig(), null, true, "连接凭证").secretConfig())
                .isNull();
    }

    @Test
    void refreshUsesRefreshEndpointWithRefreshTokenAndUpdatesCache() {
        Map<String, String> publicConfig = publicConfig(
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL, url("/refresh"),
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_JSON_PATH, "data.refreshToken");
        stubLogin("tok-1", "ref-1");
        server.stubFor(post(urlEqualTo("/refresh"))
                .withRequestBody(equalToJson("{\"refreshToken\":\"ref-1\"}"))
                .willReturn(aResponse().withStatus(200).withBody(
                        "{\"data\":{\"accessToken\":\"tok-2\",\"refreshToken\":\"ref-2\"}}")));
        AuthContext context = context(publicConfig);
        AuthResult first = strategy.apply(context);
        assertThat(first.headers()).containsEntry("Authorization", "Bearer tok-1");

        AuthResult refreshed = strategy.refresh(context, first);

        assertThat(refreshed.success()).isTrue();
        assertThat(refreshed.headers()).containsEntry("Authorization", "Bearer tok-2");
        server.verify(1, postRequestedFor(urlEqualTo("/refresh")));
        // 后续 apply 直接使用刷新后的缓存令牌
        assertThat(strategy.apply(context).headers()).containsEntry("Authorization", "Bearer tok-2");
        server.verify(1, postRequestedFor(urlEqualTo("/login")));
        // 其他仍携带旧令牌的并发 401 合并到已刷新的新令牌，不再打刷新接口
        AuthResult coalesced = strategy.refresh(context, first);
        assertThat(coalesced.headers()).containsEntry("Authorization", "Bearer tok-2");
        server.verify(1, postRequestedFor(urlEqualTo("/refresh")));
    }

    @Test
    void refreshWithoutRefreshUrlLogsInAgain() {
        Map<String, String> publicConfig = publicConfig();
        server.stubFor(post(urlEqualTo("/login")).inScenario("relogin")
                .whenScenarioStateIs("Started")
                .willReturn(aResponse().withStatus(200).withBody("{\"data\":{\"accessToken\":\"tok-1\"}}"))
                .willSetStateTo("second"));
        server.stubFor(post(urlEqualTo("/login")).inScenario("relogin")
                .whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(200).withBody("{\"data\":{\"accessToken\":\"tok-2\"}}")));
        AuthContext context = context(publicConfig);
        AuthResult first = strategy.apply(context);

        AuthResult refreshed = strategy.refresh(context, first);

        assertThat(refreshed.success()).isTrue();
        assertThat(refreshed.headers()).containsEntry("Authorization", "Bearer tok-2");
        server.verify(2, postRequestedFor(urlEqualTo("/login")));
    }

    @Test
    void refreshWithoutCachedRefreshTokenFailsClosedAndEvictsOldToken() {
        Map<String, String> publicConfig = publicConfig(
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL, url("/refresh"),
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_JSON_PATH, "data.refreshToken");
        stubLogin("tok-1", null);
        AuthContext context = context(publicConfig);
        AuthResult first = strategy.apply(context);

        AuthResult refreshed = strategy.refresh(context, first);

        assertThat(refreshed.success()).isFalse();
        assertThat(refreshed.error()).contains("缺少刷新令牌");
        server.verify(0, postRequestedFor(urlEqualTo("/refresh")));
        // 失败后旧令牌被丢弃，下一次 apply 重新登录
        strategy.apply(context);
        server.verify(2, postRequestedFor(urlEqualTo("/login")));
    }

    @Test
    void refreshEndpointFailureFailsClosed() {
        Map<String, String> publicConfig = publicConfig(
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL, url("/refresh"),
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_JSON_PATH, "data.refreshToken");
        stubLogin("tok-1", "ref-1");
        server.stubFor(post(urlEqualTo("/refresh")).willReturn(aResponse().withStatus(401)));
        AuthContext context = context(publicConfig);
        AuthResult first = strategy.apply(context);

        AuthResult refreshed = strategy.refresh(context, first);

        assertThat(refreshed.success()).isFalse();
        assertThat(refreshed.error()).contains("刷新失败").doesNotContain("ref-1").doesNotContain("tok-1");
    }

    @Test
    void credentialChangeEventInvalidatesStrategyTokenCache() {
        stubLogin("tok-1", null);
        AuthContext context = context(publicConfig());
        strategy.apply(context);
        strategy.apply(context);
        server.verify(1, postRequestedFor(urlEqualTo("/login")));

        cache.onCredentialChanged(new SourceCredentialChangedEvent("booking", "invoke", 5L));

        strategy.apply(context);
        server.verify(2, postRequestedFor(urlEqualTo("/login")));
    }

    @Test
    void refreshAheadWindowUsesRefreshEndpointInsteadOfLoggingIn() {
        Map<String, String> publicConfig = publicConfig(
                FormLoginTokenAuthStrategy.CONFIG_TOKEN_TTL_SECONDS, "100",
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_AHEAD_SECONDS, "60",
                FormLoginTokenAuthStrategy.CONFIG_TOKEN_JSON_PATH, "data.access_token",
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL, url("/refresh"),
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_FIELD, "refresh_token",
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_JSON_PATH, "data.refresh_token");
        server.stubFor(post(urlEqualTo("/login")).willReturn(aResponse()
                .withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"data\":{\"access_token\":\"tok-1\",\"refresh_token\":\"ref-1\"}}")));
        server.stubFor(post(urlEqualTo("/refresh"))
                .withRequestBody(equalToJson("{\"refresh_token\":\"ref-1\"}"))
                .willReturn(aResponse().withStatus(200).withBody(
                        "{\"data\":{\"access_token\":\"tok-2\",\"refresh_token\":\"ref-2\"}}")));
        AuthContext context = context(publicConfig);
        assertThat(strategy.apply(context).headers()).containsEntry("Authorization", "Bearer tok-1");

        // TTL 100 秒、提前 60 秒刷新：40 秒后进入提前刷新窗口，应走刷新接口而不是重新登录
        clock.advanceSeconds(41);
        AuthResult renewed = strategy.apply(context);

        assertThat(renewed.success()).isTrue();
        assertThat(renewed.headers()).containsEntry("Authorization", "Bearer tok-2");
        server.verify(1, postRequestedFor(urlEqualTo("/login")));
        server.verify(1, postRequestedFor(urlEqualTo("/refresh")));
        // 缓存中已换成刷新令牌 ref-2，再进入窗口时继续用新刷新令牌换新
        server.stubFor(post(urlEqualTo("/refresh"))
                .withRequestBody(equalToJson("{\"refresh_token\":\"ref-2\"}"))
                .willReturn(aResponse().withStatus(200).withBody(
                        "{\"data\":{\"access_token\":\"tok-3\",\"refresh_token\":\"ref-3\"}}")));
        clock.advanceSeconds(41);
        assertThat(strategy.apply(context).headers()).containsEntry("Authorization", "Bearer tok-3");
        server.verify(2, postRequestedFor(urlEqualTo("/refresh")));
        server.verify(1, postRequestedFor(urlEqualTo("/login")));
    }

    @Test
    void refreshAheadFailureFailsClosedThenNextApplyLogsInAgain() {
        Map<String, String> publicConfig = publicConfig(
                FormLoginTokenAuthStrategy.CONFIG_TOKEN_TTL_SECONDS, "100",
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_AHEAD_SECONDS, "60",
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL, url("/refresh"),
                FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_JSON_PATH, "data.refreshToken");
        server.stubFor(post(urlEqualTo("/login")).inScenario("relogin")
                .whenScenarioStateIs("Started")
                .willReturn(aResponse().withStatus(200).withBody(
                        "{\"data\":{\"accessToken\":\"tok-1\",\"refreshToken\":\"ref-1\"}}"))
                .willSetStateTo("second"));
        server.stubFor(post(urlEqualTo("/login")).inScenario("relogin")
                .whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(200).withBody(
                        "{\"data\":{\"accessToken\":\"tok-2\",\"refreshToken\":\"ref-2\"}}")));
        server.stubFor(post(urlEqualTo("/refresh")).willReturn(aResponse().withStatus(401)));
        AuthContext context = context(publicConfig);
        assertThat(strategy.apply(context).headers()).containsEntry("Authorization", "Bearer tok-1");

        clock.advanceSeconds(41);
        AuthResult failed = strategy.apply(context);

        assertThat(failed.success()).isFalse();
        assertThat(failed.error()).contains("刷新失败");
        server.verify(1, postRequestedFor(urlEqualTo("/refresh")));
        // 刷新失败驱逐旧条目，下一次 apply 重新走登录
        AuthResult relogged = strategy.apply(context);
        assertThat(relogged.success()).isTrue();
        assertThat(relogged.headers()).containsEntry("Authorization", "Bearer tok-2");
        server.verify(2, postRequestedFor(urlEqualTo("/login")));
        server.verify(1, postRequestedFor(urlEqualTo("/refresh")));
    }

    @Test
    void jsonPathReaderHandlesDottedAndIndexedPaths() throws Exception {
        var root = new ObjectMapper().readTree(
                "{\"a\":{\"b\":\"x\"},\"list\":[{\"v\":1},{\"v\":\"two\"}],\"empty\":\"\"}");

        assertThat(FormLoginTokenAuthStrategy.readText(root, "a.b")).isEqualTo("x");
        assertThat(FormLoginTokenAuthStrategy.readText(root, "$.a.b")).isEqualTo("x");
        assertThat(FormLoginTokenAuthStrategy.readText(root, "list[1].v")).isEqualTo("two");
        assertThat(FormLoginTokenAuthStrategy.readText(root, "list[0].v")).isEqualTo("1");
        assertThat(FormLoginTokenAuthStrategy.readText(root, "list[9].v")).isNull();
        assertThat(FormLoginTokenAuthStrategy.readText(root, "a.missing")).isNull();
        assertThat(FormLoginTokenAuthStrategy.readText(root, "empty")).isNull();
        assertThat(FormLoginTokenAuthStrategy.readText(root, "a")).isNull();
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void advanceSeconds(long seconds) {
            instant = instant.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
