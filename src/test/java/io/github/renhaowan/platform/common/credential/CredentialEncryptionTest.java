package io.github.renhaowan.platform.common.credential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class CredentialEncryptionTest {

    private static final String KEY_CURRENT = key('a');
    private static final String KEY_PREVIOUS = key('b');

    private static String key(char fill) {
        byte[] bytes = new byte[32];
        java.util.Arrays.fill(bytes, (byte) fill);
        return Base64.getEncoder().encodeToString(bytes);
    }

    @Test
    void missingCurrentKeyRejectsStartup() {
        assertThatThrownBy(() -> new CredentialEncryption("", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CREDENTIAL_ENCRYPTION_KEY");
    }

    @Test
    void keyWithWrongLengthRejectsStartup() {
        String shortKey = Base64.getEncoder().encodeToString("0123456789abcdef".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> new CredentialEncryption(shortKey, ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32");
    }

    @Test
    void encryptDecryptRoundTripAndCiphertextFormat() {
        CredentialEncryption encryption = new CredentialEncryption(KEY_CURRENT, "");
        String aad = CredentialAad.sourceCredential("booking", "invoke");

        String ciphertext = encryption.encrypt("super-secret", aad);

        assertThat(ciphertext).startsWith("enc:v1:").doesNotContain("super-secret");
        assertThat(encryption.isEncrypted(ciphertext)).isTrue();
        assertThat(encryption.isEncryptedWithCurrentKey(ciphertext)).isTrue();
        assertThat(encryption.decrypt(ciphertext, aad)).isEqualTo("super-secret");
        // 每条密文独立随机 IV，同一明文两次加密密文不同
        assertThat(encryption.encrypt("super-secret", aad)).isNotEqualTo(ciphertext);
    }

    @Test
    void decryptingWithWrongAadFailsWithoutLeakingSecrets() {
        CredentialEncryption encryption = new CredentialEncryption(KEY_CURRENT, "");
        String ciphertext = encryption.encrypt("super-secret",
                CredentialAad.sourceCredential("booking", "invoke"));

        assertThatThrownBy(() -> encryption.decrypt(ciphertext,
                CredentialAad.sourceCredential("expense", "invoke")))
                .isInstanceOf(CredentialEncryptionException.class)
                .hasMessage("凭证无法解密")
                .hasMessageNotContaining("super-secret")
                .hasMessageNotContaining(ciphertext);
    }

    @Test
    void previousKeyDecryptsOldCiphertextAndReencryptWithCurrentKeySucceeds() {
        String aad = CredentialAad.sourceCredential("booking", "invoke");
        String oldCiphertext = new CredentialEncryption(KEY_PREVIOUS, "").encrypt("old-secret", aad);
        CredentialEncryption rotated = new CredentialEncryption(KEY_CURRENT, KEY_PREVIOUS);

        assertThat(rotated.isEncryptedWithCurrentKey(oldCiphertext)).isFalse();
        String plain = rotated.decrypt(oldCiphertext, aad);
        assertThat(plain).isEqualTo("old-secret");
        String rewritten = rotated.encrypt(plain, aad);
        assertThat(rotated.isEncryptedWithCurrentKey(rewritten)).isTrue();
        assertThat(rotated.decrypt(rewritten, aad)).isEqualTo("old-secret");
    }

    @Test
    void ciphertextEncryptedWithUnknownKeyFailsClosed() {
        String ciphertext = new CredentialEncryption(KEY_PREVIOUS, "").encrypt("old-secret", "aad");
        CredentialEncryption encryption = new CredentialEncryption(KEY_CURRENT, "");

        assertThatThrownBy(() -> encryption.decrypt(ciphertext, "aad"))
                .isInstanceOf(CredentialEncryptionException.class)
                .hasMessage("凭证无法解密");
    }

    @Test
    void plaintextIsNotMistakenForCiphertext() {
        CredentialEncryption encryption = new CredentialEncryption(KEY_CURRENT, "");
        assertThat(encryption.isEncrypted("plain-value")).isFalse();
        assertThat(encryption.isEncryptedWithCurrentKey("plain-value")).isFalse();
        assertThatThrownBy(() -> encryption.decrypt("plain-value", "aad"))
                .isInstanceOf(CredentialEncryptionException.class);
    }

    @Test
    void nullAndEmptyValuesPassThrough() {
        CredentialEncryption encryption = new CredentialEncryption(KEY_CURRENT, "");
        assertThat(encryption.encrypt(null, "aad")).isNull();
        assertThat(encryption.encrypt("", "aad")).isEmpty();
        assertThat(encryption.decrypt(null, "aad")).isNull();
        assertThat(encryption.decrypt("", "aad")).isEmpty();
    }
}
