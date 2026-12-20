package io.github.renhaowan.platform.common.credential;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 凭证加解密：AES-256-GCM，每条密文独立随机 IV，AAD 绑定用途与归属。
 * <p>
 * 密钥来自环境变量 {@code CREDENTIAL_ENCRYPTION_KEY}（32 字节 Base64），始终必填、缺失拒绝启动；
 * 可选的 {@code CREDENTIAL_ENCRYPTION_KEY_PREVIOUS} 用于密钥轮换期间解密旧密文。
 * 密文格式 {@code enc:v1:<keyId>:<base64(iv || ciphertext)>}，keyId 为密钥摘要前缀。
 */
@Component
public class CredentialEncryption {

    private static final String PREFIX = "enc:v1:";
    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Map<String, SecretKeySpec> keysById = new LinkedHashMap<>();
    private final String currentKeyId;

    public CredentialEncryption(@Value("${CREDENTIAL_ENCRYPTION_KEY:}") String currentKey,
                                @Value("${CREDENTIAL_ENCRYPTION_KEY_PREVIOUS:}") String previousKey) {
        SecretKeySpec current = parseKey(currentKey, "CREDENTIAL_ENCRYPTION_KEY", true);
        this.currentKeyId = keyId(current);
        keysById.put(currentKeyId, current);
        if (previousKey != null && !previousKey.isBlank()) {
            SecretKeySpec previous = parseKey(previousKey, "CREDENTIAL_ENCRYPTION_KEY_PREVIOUS", false);
            keysById.putIfAbsent(keyId(previous), previous);
        }
    }

    public String currentKeyId() {
        return currentKeyId;
    }

    public boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX) && value.indexOf(':', PREFIX.length()) > PREFIX.length();
    }

    public boolean isEncryptedWithCurrentKey(String value) {
        if (!isEncrypted(value)) {
            return false;
        }
        String rest = value.substring(PREFIX.length());
        int colon = rest.indexOf(':');
        return colon > 0 && currentKeyId.equals(rest.substring(0, colon));
    }

    public String encrypt(String plaintext, String aad) {
        if (plaintext == null || plaintext.isEmpty()) {
            return plaintext == null ? null : "";
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, keysById.get(currentKeyId), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD((aad == null ? "" : aad).getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return PREFIX + currentKeyId + ":" + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new CredentialEncryptionException("凭证加密失败");
        }
    }

    public String decrypt(String ciphertext, String aad) {
        if (ciphertext == null || ciphertext.isEmpty()) {
            return ciphertext == null ? null : "";
        }
        if (!isEncrypted(ciphertext)) {
            throw new CredentialEncryptionException("凭证无法解密");
        }
        try {
            String rest = ciphertext.substring(PREFIX.length());
            int colon = rest.indexOf(':');
            String keyId = rest.substring(0, colon);
            SecretKeySpec key = keysById.get(keyId);
            if (key == null) {
                throw new CredentialEncryptionException("凭证无法解密");
            }
            byte[] combined = Base64.getDecoder().decode(rest.substring(colon + 1));
            if (combined.length <= IV_BYTES) {
                throw new CredentialEncryptionException("凭证无法解密");
            }
            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_BYTES);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD((aad == null ? "" : aad).getBytes(StandardCharsets.UTF_8));
            byte[] plain = cipher.doFinal(combined, IV_BYTES, combined.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (CredentialEncryptionException e) {
            throw e;
        } catch (Exception e) {
            throw new CredentialEncryptionException("凭证无法解密");
        }
    }

    private static SecretKeySpec parseKey(String value, String name, boolean required) {
        if (value == null || value.isBlank()) {
            if (required) {
                throw new IllegalStateException(name + " 未配置；请提供 32 字节 Base64 密钥");
            }
            return null;
        }
        try {
            byte[] key = Base64.getDecoder().decode(value.trim());
            if (key.length != 32) {
                throw new IllegalArgumentException("长度不是 32 字节");
            }
            return new SecretKeySpec(key, "AES");
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(name + " 必须是 32 字节的 Base64 字符串");
        }
    }

    private static String keyId(SecretKeySpec key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getEncoded());
            return HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
