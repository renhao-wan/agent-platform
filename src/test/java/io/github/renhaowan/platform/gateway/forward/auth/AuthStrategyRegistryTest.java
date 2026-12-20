package io.github.renhaowan.platform.gateway.forward.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AuthStrategyRegistryTest {

    private static AuthContext context(String authType, Map<String, String> config) {
        return new AuthContext("booking", authType, "GET", "http://backend.local/x",
                null, "emp-1", config);
    }

    @Test
    void unconfiguredTypeDefaultsToStaticHeader() {
        AuthStrategyRegistry registry = new AuthStrategyRegistry(List.of(new StaticHeaderAuthStrategy()));

        AuthResult result = registry.authenticate(context(null, Map.of(
                StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key",
                StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, "secret")));

        assertThat(result.success()).isTrue();
        assertThat(result.headers()).containsEntry("X-Service-Key", "secret");
    }

    @Test
    void unknownStrategyFailsClosedInsteadOfSendingWithoutAuth() {
        AuthStrategyRegistry registry = new AuthStrategyRegistry(List.of(new StaticHeaderAuthStrategy()));

        AuthResult result = registry.authenticate(context("oauth2", Map.of()));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("oauth2");
        assertThat(result.headers()).isEmpty();
    }

    @Test
    void strategyExceptionBecomesFailureInsteadOfEscapingToTheLoop() {
        AuthStrategy broken = new AuthStrategy() {
            @Override
            public String type() {
                return "broken";
            }

            @Override
            public AuthResult apply(AuthContext context) {
                throw new IllegalStateException("token endpoint unreachable");
            }
        };
        AuthStrategyRegistry registry = new AuthStrategyRegistry(List.of(broken));

        AuthResult result = registry.authenticate(context("broken", Map.of()));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("broken").contains("token endpoint unreachable");
    }

    @Test
    void duplicateStrategyTypesFailFastAtStartup() {
        AuthStrategy one = fixed("dup");
        AuthStrategy two = fixed("dup");

        assertThatThrownBy(() -> new AuthStrategyRegistry(List.of(one, two)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dup");
    }

    private static AuthStrategy fixed(String type) {
        return new AuthStrategy() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public AuthResult apply(AuthContext context) {
                return AuthResult.none();
            }
        };
    }
}
