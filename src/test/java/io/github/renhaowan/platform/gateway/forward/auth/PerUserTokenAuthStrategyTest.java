package io.github.renhaowan.platform.gateway.forward.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class PerUserTokenAuthStrategyTest {

    private final PerUserTokenAuthStrategy strategy = new PerUserTokenAuthStrategy();

    @Test
    void defaultHeaderIsAuthorizationBearer() {
        AuthResult result = strategy.apply(new AuthContext("iot", "invoke", PerUserTokenAuthStrategy.TYPE,
                "GET", "http://iot.local/api", null, Map.of(),
                Map.of(PerUserTokenAuthStrategy.CONFIG_TOKEN, "personal-token")));

        assertThat(result.success()).isTrue();
        assertThat(result.headers()).containsExactly(Map.entry("Authorization", "Bearer personal-token"));
        assertThat(strategy.supportsRefresh()).isFalse();
    }

    @Test
    void customHeaderAndEmptyPrefixSendRawToken() {
        AuthResult result = strategy.apply(new AuthContext("iot", "invoke", PerUserTokenAuthStrategy.TYPE,
                "GET", "http://iot.local/api", null,
                Map.of(PerUserTokenAuthStrategy.CONFIG_HEADER_NAME, "X-Token",
                        PerUserTokenAuthStrategy.CONFIG_TOKEN_PREFIX, ""),
                Map.of(PerUserTokenAuthStrategy.CONFIG_TOKEN, "raw-token")));

        assertThat(result.success()).isTrue();
        assertThat(result.headers()).containsExactly(Map.entry("X-Token", "raw-token"));
    }

    @Test
    void missingTokenFailsClosed() {
        AuthResult result = strategy.apply(new AuthContext("iot", "invoke", PerUserTokenAuthStrategy.TYPE,
                "GET", "http://iot.local/api", null, Map.of(), Map.of()));

        assertThat(result.success()).isFalse();
    }
}
