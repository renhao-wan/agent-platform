package io.github.renhaowan.platform.gateway.forward.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class StaticHeaderAuthStrategyTest {

    private final StaticHeaderAuthStrategy strategy = new StaticHeaderAuthStrategy();

    private AuthContext context(Map<String, String> config) {
        return new AuthContext("booking", AuthStrategy.DEFAULT_TYPE, "GET",
                "http://backend.local/bookings", null, "emp-1", config);
    }

    @Test
    void returnsConfiguredHeader() {
        AuthResult result = strategy.apply(context(Map.of(
                StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key",
                StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, "secret")));

        assertThat(result.success()).isTrue();
        assertThat(result.headers()).containsExactly(Map.entry("X-Service-Key", "secret"));
        assertThat(result.queryParams()).isEmpty();
    }

    @Test
    void returnsNoMaterialWhenHeaderNameIsMissing() {
        AuthResult result = strategy.apply(context(Map.of()));

        assertThat(result.success()).isTrue();
        assertThat(result.headers()).isEmpty();
        assertThat(result.queryParams()).isEmpty();
    }

    @Test
    void missingHeaderValueStillProducesEmptyValueLikeTheOldForwarder() {
        AuthResult result = strategy.apply(context(Map.of(
                StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key")));

        assertThat(result.success()).isTrue();
        assertThat(result.headers()).containsEntry("X-Service-Key", "");
    }
}
