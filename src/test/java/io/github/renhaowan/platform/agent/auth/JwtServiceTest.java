package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.renhaowan.platform.agent.auth.impl.PasswordAuthenticator;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

    private final JwtService jwtService = new JwtService("unit-test-secret-0123456789abcdef0123456789abcdef");

    @Test
    void issueThenParseRoundTripsUid() {
        String token = jwtService.issue(42L, "console");

        assertThat(jwtService.parse(token)).isEqualTo(new JwtService.TokenClaims(42L, "console"));
    }

    @Test
    void parseRejectsTokenSignedWithForeignSecret() {
        String token = new JwtService("another-secret-0123456789abcdef0123456789abcdef")
                .issue(1L, "console");

        assertThatThrownBy(() -> jwtService.parse(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void parseRejectsGarbageInput() {
        assertThatThrownBy(() -> jwtService.parse("not-a-jwt")).isInstanceOf(JwtException.class);
    }

    @Test
    void missingSecretIsRejectedAtStartup() {
        assertThatThrownBy(() -> new JwtService(""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }

    @Test
    void shortSecretIsRejectedInsteadOfDerived() {
        // 短密钥不再派生：HS256 的 256 位下限是硬要求，弱密钥直接拒绝启动
        assertThatThrownBy(() -> new JwtService("dev-jwt-secret-please-change"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void tokenCarriesNoRoleClaim() {
        // 角色是服务端可变状态，token 只证明身份；旧 token 里残留的 role claim 也必须被忽略
        String token = jwtService.issue(9L, "console");

        assertThat(jwtService.parse(token).uid()).isEqualTo(9L);
        assertThat(token.split("\\.")).hasSize(3);
    }

    @Test
    void callerIdRoundTripsAsCallerIdentityNotAuthorization() {
        String token = jwtService.issue(42L, "feishu");

        // cid 是服务端签发的调用方身份（不变），与每请求回库加载的角色/权限是两回事
        assertThat(jwtService.parse(token)).isEqualTo(new JwtService.TokenClaims(42L, "feishu"));
    }

    @Test
    void blankCallerIdIsRejectedOnIssue() {
        assertThatThrownBy(() -> jwtService.issue(42L, " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cid");
    }
}
