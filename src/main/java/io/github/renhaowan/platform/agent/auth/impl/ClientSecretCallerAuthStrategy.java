package io.github.renhaowan.platform.agent.auth.impl;

import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.CallerAuthStrategy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 第三方调用方认证方式：管理员创建时签发密钥，交换接口按摘要常量时间比对。 */
@Component
public class ClientSecretCallerAuthStrategy implements CallerAuthStrategy {

    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public String authType() {
        return ApiClientService.AUTH_CLIENT_SECRET;
    }

    @Override
    public String label() {
        return "调用方密钥";
    }

    @Override
    public boolean secretCredential() {
        return true;
    }

    @Override
    public boolean manuallyToggleable() {
        return true;
    }

    @Override
    public Optional<IssuedSecret> issueSecret() {
        String secret = generateSecret();
        return Optional.of(new IssuedSecret(secret, hashSecret(secret)));
    }

    @Override
    public boolean verifyCredential(String storedHash, String providedSecret) {
        if (storedHash == null || storedHash.isBlank() || providedSecret == null || providedSecret.isBlank()) {
            return false;
        }
        return constantTimeEquals(storedHash, hashSecret(providedSecret));
    }

    private static String generateSecret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hashSecret(String secret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 摘要值按字节做常量时间比较，避免逐字符比较的时序侧信道。 */
    private static boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
}
