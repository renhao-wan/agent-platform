package io.github.renhaowan.platform.gateway.forward.auth;

import static org.assertj.core.api.Assertions.assertThat;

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
}
