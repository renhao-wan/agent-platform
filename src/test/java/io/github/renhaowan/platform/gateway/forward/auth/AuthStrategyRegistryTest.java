package io.github.renhaowan.platform.gateway.forward.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AuthStrategyRegistryTest {

    private static AuthContext context(String authType, Map<String, String> publicConfig,
                                       Map<String, String> secretConfig) {
        return new AuthContext("booking", authType, "GET", "http://backend.local/x",
                null, publicConfig, secretConfig);
    }

    @Test
    void unconfiguredTypeDefaultsToStaticHeader() {
        AuthStrategyRegistry registry = new AuthStrategyRegistry(List.of(new StaticHeaderAuthStrategy()));

        AuthResult result = registry.authenticate(context(null,
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, "X-Service-Key"),
                Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, "secret")));

        assertThat(result.success()).isTrue();
        assertThat(result.headers()).containsEntry("X-Service-Key", "secret");
    }

    @Test
    void unknownStrategyFailsClosedInsteadOfSendingWithoutAuth() {
        AuthStrategyRegistry registry = new AuthStrategyRegistry(List.of(new StaticHeaderAuthStrategy()));

        AuthResult result = registry.authenticate(context("oauth2", Map.of(), Map.of()));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("oauth2");
        assertThat(result.headers()).isEmpty();
    }

    @Test
    void strategyExceptionBecomesFailureWithoutLeakingInternalDetail() {
        AuthStrategy broken = new AuthStrategy() {
            @Override
            public String type() {
                return "broken";
            }

            @Override
            public AuthResult apply(AuthContext context) {
                throw new IllegalStateException("token endpoint unreachable http://internal/secret");
            }
        };
        AuthStrategyRegistry registry = new AuthStrategyRegistry(List.of(broken));

        AuthResult result = registry.authenticate(context("broken", Map.of(), Map.of()));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("broken").doesNotContain("token endpoint").doesNotContain("internal");
    }

    @Test
    void duplicateStrategyTypesFailFastAtStartup() {
        AuthStrategy one = fixed("dup");
        AuthStrategy two = fixed("dup");

        assertThatThrownBy(() -> new AuthStrategyRegistry(List.of(one, two)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dup");
    }

    @Test
    void findNormalizesTypeAndConfigurableTypesExcludePerUserToken() {
        AuthStrategyRegistry registry = new AuthStrategyRegistry(List.of(
                new PerUserTokenAuthStrategy(), new StaticHeaderAuthStrategy(), new NoneAuthStrategy()));

        assertThat(registry.find("  STATIC-HEADER ")).get().isInstanceOf(StaticHeaderAuthStrategy.class);
        assertThat(registry.find(" ")).isEmpty();
        assertThat(registry.find("missing")).isEmpty();
        assertThat(registry.configurableTypes()).containsExactly("none", "static-header");
    }

    @Test
    void supportsRefreshAndRefreshDelegateToStrategy() {
        AuthStrategy refreshable = new AuthStrategy() {
            @Override
            public String type() {
                return "refreshable";
            }

            @Override
            public AuthResult apply(AuthContext context) {
                return AuthResult.ok(Map.of("Authorization", "Bearer old"));
            }

            @Override
            public boolean supportsRefresh() {
                return true;
            }

            @Override
            public AuthResult refresh(AuthContext context, AuthResult previousAuth) {
                String previous = previousAuth.headers().get("Authorization");
                return AuthResult.ok(Map.of("Authorization",
                        "Bearer new".equals(previous) ? "Bearer new" : "Bearer refreshed"));
            }
        };
        AuthStrategyRegistry registry = new AuthStrategyRegistry(
                List.of(new StaticHeaderAuthStrategy(), refreshable));

        AuthContext refreshableContext = context("refreshable", Map.of(), Map.of());
        assertThat(registry.supportsRefresh(refreshableContext)).isTrue();
        assertThat(registry.supportsRefresh(context("static-header", Map.of(), Map.of()))).isFalse();
        assertThat(registry.supportsRefresh(context("missing", Map.of(), Map.of()))).isFalse();

        AuthResult refreshed = registry.refresh(refreshableContext,
                AuthResult.ok(Map.of("Authorization", "Bearer old")));
        assertThat(refreshed.success()).isTrue();
        assertThat(refreshed.headers()).containsEntry("Authorization", "Bearer refreshed");
    }

    @Test
    void refreshExceptionBecomesSafeFailureWithoutLeakingInternalDetail() {
        AuthStrategy broken = new AuthStrategy() {
            @Override
            public String type() {
                return "broken";
            }

            @Override
            public AuthResult apply(AuthContext context) {
                return AuthResult.none();
            }

            @Override
            public boolean supportsRefresh() {
                return true;
            }

            @Override
            public AuthResult refresh(AuthContext context, AuthResult previousAuth) {
                throw new IllegalStateException("refresh endpoint http://internal/secret failed");
            }
        };
        AuthStrategyRegistry registry = new AuthStrategyRegistry(List.of(broken));

        AuthResult result = registry.refresh(context("broken", Map.of(), Map.of()), AuthResult.none());

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("broken")
                .doesNotContain("refresh endpoint").doesNotContain("internal");
        assertThat(registry.refresh(context("missing", Map.of(), Map.of()), AuthResult.none()).success())
                .isFalse();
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
