package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.renhaowan.platform.agent.auth.CallerAuthStrategy;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 调用方认证策略：密钥签发/校验由策略自身完成，无密钥策略拒绝签发与校验。 */
class ClientSecretCallerAuthStrategyTest {

    private final ClientSecretCallerAuthStrategy strategy = new ClientSecretCallerAuthStrategy();

    @Test
    void issueSecretAndVerifyCredentialRoundTrip() {
        CallerAuthStrategy.IssuedSecret issued = strategy.issueSecret().orElseThrow();

        assertThat(issued.plaintext()).isNotBlank().hasSizeGreaterThanOrEqualTo(40);
        assertThat(issued.hash()).hasSize(64).isNotEqualTo(issued.plaintext());
        assertThat(strategy.verifyCredential(issued.hash(), issued.plaintext())).isTrue();
        assertThat(strategy.verifyCredential(issued.hash(), issued.plaintext() + "x")).isFalse();
        assertThat(strategy.verifyCredential(null, issued.plaintext())).isFalse();
        assertThat(strategy.verifyCredential(issued.hash(), " ")).isFalse();
    }

    @Test
    void nonSecretStrategiesDoNotIssueOrVerifySecrets() {
        List<CallerAuthStrategy> strategies = List.of(
                new AccountSessionCallerAuthStrategy(), new FeishuEventCallerAuthStrategy());

        for (CallerAuthStrategy strategy : strategies) {
            assertThat(strategy.secretCredential()).isFalse();
            assertThat(strategy.issueSecret()).isEmpty();
            assertThat(strategy.verifyCredential("hash", "secret")).isFalse();
        }
        assertThatThrownBy(() -> new CallerAuthStrategyRegistry(strategies).require("missing"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing");
    }
}
