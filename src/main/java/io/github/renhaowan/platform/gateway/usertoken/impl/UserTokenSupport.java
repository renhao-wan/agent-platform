package io.github.renhaowan.platform.gateway.usertoken.impl;

import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** 每用户令牌用例共享的纯规则：模式能力判断、随机码、摘要与长度限制。 */
final class UserTokenSupport {

    static final int MAX_TOKEN_LENGTH = 8192;
    static final int MAX_REASON_LENGTH = 200;

    private static final SecureRandom RANDOM = new SecureRandom();

    private UserTokenSupport() {
    }

    static boolean isPerUserToken(SourceConnection connection) {
        return connection != null && OutboundIdentityMode.from(connection.getIdentityMode())
                .map(OutboundIdentityMode::usesUserToken)
                .orElse(false);
    }

    static boolean hasVerifyConfig(SourceConnection connection) {
        return connection != null
                && connection.getUserTokenVerifyUrl() != null
                && !connection.getUserTokenVerifyUrl().isBlank()
                && connection.getUserTokenUsernameJsonPath() != null
                && !connection.getUserTokenUsernameJsonPath().isBlank();
    }

    static String randomCode() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String truncateReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "令牌失效";
        }
        return reason.length() <= MAX_REASON_LENGTH ? reason : reason.substring(0, MAX_REASON_LENGTH);
    }
}
