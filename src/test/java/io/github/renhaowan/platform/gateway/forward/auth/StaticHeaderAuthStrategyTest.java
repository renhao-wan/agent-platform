package io.github.renhaowan.platform.gateway.forward.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;

class StaticHeaderAuthStrategyTest {

    private final StaticHeaderAuthStrategy strategy = new StaticHeaderAuthStrategy();

    private AuthContext context(Map<String, String> publicConfig, Map<String, String> secretConfig) {
        return new AuthContext("booking", AuthStrategy.DEFAULT_TYPE, "GET",
                "http://backend.local/bookings", null, publicConfig, secretConfig);
    }

    @Test
    void returnsConfiguredHeader() {
        AuthResult result = strategy.apply(context(
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key"),
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, "secret")));

        assertThat(result.success()).isTrue();
        assertThat(result.headers()).containsExactly(Map.entry("X-Service-Key", "secret"));
        assertThat(result.queryParams()).isEmpty();
    }

    @Test
    void missingHeaderNameFailsClosedInsteadOfSendingWithoutAuth() {
        AuthResult result = strategy.apply(context(Map.of(),
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, "secret")));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("headerName");
        assertThat(result.headers()).isEmpty();
    }

    @Test
    void missingHeaderValueFailsClosed() {
        AuthResult result = strategy.apply(context(
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key"), Map.of()));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("headerValue");
        assertThat(result.headers()).isEmpty();
    }

    @Test
    void blankHeaderNameFailsClosed() {
        AuthResult result = strategy.apply(context(
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "  "),
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, "secret")));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("headerName");
    }

    @Test
    void noneStrategyExplicitlySendsNoAuthMaterial() {
        AuthResult result = new NoneAuthStrategy().apply(context(Map.of(), Map.of()));

        assertThat(result.success()).isTrue();
        assertThat(result.headers()).isEmpty();
        assertThat(result.queryParams()).isEmpty();
    }

    @Test
    void normalizeCredentialConfigTrimsPublicConfigAndHonorsKeepSecret() {
        AuthStrategy.NormalizedConfig normalized = strategy.normalizeCredentialConfig(
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "  X-Service-Key  "),
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, "secret"), false, "连接凭证");

        assertThat(normalized.publicConfig()).containsExactly(
                Map.entry(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key"));
        assertThat(normalized.secretConfig()).containsExactly(
                Map.entry(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, "secret"));

        assertThatThrownBy(() -> strategy.normalizePublicConfig(Map.of(), "连接凭证"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("headerName 不能为空");
        assertThatThrownBy(() -> strategy.normalizeCredentialConfig(
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key"), null, false, "连接凭证"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("headerValue 不能为空");

        AuthStrategy.NormalizedConfig kept = strategy.normalizeCredentialConfig(
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key"), null, true, "连接凭证");
        assertThat(kept.secretConfig()).isNull();
    }
}
