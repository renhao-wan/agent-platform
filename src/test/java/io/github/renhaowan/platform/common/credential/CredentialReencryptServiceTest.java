package io.github.renhaowan.platform.common.credential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class CredentialReencryptServiceTest {

    private static final String KEY_CURRENT = key('a');
    private static final String KEY_PREVIOUS = key('b');

    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final CredentialEncryption encryption = new CredentialEncryption(KEY_CURRENT, KEY_PREVIOUS);
    private final CredentialEncryption oldEncryption = new CredentialEncryption(KEY_PREVIOUS, "");
    private final CredentialReencryptService service =
            new CredentialReencryptService(jdbcTemplate, encryption);

    private static String key(char fill) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) fill);
        return Base64.getEncoder().encodeToString(bytes);
    }

    @Test
    void reencryptsOldSourceAndModelSecretsToCurrentKey() {
        String sourceAad = CredentialAad.sourceCredential("booking", "invoke");
        String modelAadOne = CredentialAad.aiModel("1");
        String modelAadTwo = CredentialAad.aiModel("2");
        String oldSource = oldEncryption.encrypt("source-secret", sourceAad);
        String oldModel = oldEncryption.encrypt("model-secret", modelAadOne);
        String plainModel = "legacy-plain";

        when(jdbcTemplate.queryForList(contains("SELECT id, source_key"))).thenReturn(List.of(
                Map.of("id", 10L, "source_key", "booking", "purpose", "invoke",
                        "secret_ciphertext", oldSource)));
        when(jdbcTemplate.queryForList(contains("SELECT id, name, api_key"))).thenReturn(List.of(
                Map.of("id", 1L, "name", "主模型", "api_key", oldModel),
                Map.of("id", 2L, "name", "备选", "api_key", plainModel)));
        List<List<Object>> updates = new ArrayList<>();
        when(jdbcTemplate.update(anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(invocation -> {
                    updates.add(Arrays.asList(invocation.getArguments()));
                    return 1;
                });
        when(jdbcTemplate.queryForList(contains("SELECT secret_ciphertext"), eq(String.class))).thenReturn(List.of(
                encryption.encrypt("source-secret", sourceAad)));
        when(jdbcTemplate.queryForList(contains("SELECT api_key FROM ai_model_config"), eq(String.class))).thenReturn(List.of(
                encryption.encrypt("model-secret", modelAadOne),
                encryption.encrypt("legacy-plain", modelAadTwo)));

        CredentialReencryptService.Report report = service.reencryptAll();

        assertThat(report.reencryptedSourceCredentials()).isEqualTo(1);
        assertThat(report.reencryptedModelKeys()).isEqualTo(2);
        assertThat(report.failures()).isZero();
        assertThat(report.remainingNonCurrent()).isZero();
        assertThat(updates).hasSize(3);
        assertThat((String) updates.get(0).get(0)).contains("UPDATE source_credential");
        assertThat((String) updates.get(0).get(1)).startsWith("enc:v1:").doesNotContain("source-secret");
        assertThat(encryption.decrypt((String) updates.get(0).get(1), sourceAad)).isEqualTo("source-secret");
        assertThat(updates.get(0).get(3)).isEqualTo(oldSource);
        assertThat((String) updates.get(1).get(0)).contains("UPDATE ai_model_config SET api_key = ? WHERE id = ?");
        assertThat(updates.get(1).get(2)).isEqualTo(1L);
        assertThat(encryption.decrypt((String) updates.get(1).get(1), modelAadOne)).isEqualTo("model-secret");
        assertThat(updates.get(1).get(3)).isEqualTo(oldModel);
        assertThat(updates.get(2).get(2)).isEqualTo(2L);
        assertThat(encryption.decrypt((String) updates.get(2).get(1), modelAadTwo)).isEqualTo("legacy-plain");
        assertThat(updates.get(2).get(3)).isEqualTo(plainModel);
    }

    @Test
    void alreadyCurrentRecordsAreSkippedSoRerunIsIdempotent() {
        String sourceAad = CredentialAad.sourceCredential("booking", "invoke");
        String modelAad = CredentialAad.aiModel("1");
        String currentSource = encryption.encrypt("source-secret", sourceAad);
        String currentModel = encryption.encrypt("model-secret", modelAad);
        when(jdbcTemplate.queryForList(contains("SELECT id, source_key"))).thenReturn(List.of(
                Map.of("id", 10L, "source_key", "booking", "purpose", "invoke",
                        "secret_ciphertext", currentSource)));
        when(jdbcTemplate.queryForList(contains("SELECT id, name, api_key"))).thenReturn(List.of(
                Map.of("id", 1L, "name", "主模型", "api_key", currentModel)));
        when(jdbcTemplate.queryForList(contains("SELECT secret_ciphertext"), eq(String.class))).thenReturn(List.of(currentSource));
        when(jdbcTemplate.queryForList(contains("SELECT api_key FROM ai_model_config"), eq(String.class)))
                .thenReturn(List.of(currentModel));

        CredentialReencryptService.Report report = service.reencryptAll();

        assertThat(report.reencryptedSourceCredentials()).isZero();
        assertThat(report.reencryptedModelKeys()).isZero();
        assertThat(report.failures()).isZero();
        assertThat(report.remainingNonCurrent()).isZero();
        verify(jdbcTemplate, never()).update(anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void undecryptableRecordsAreSkippedAndCountedWithoutThrowing() {
        String badSource = "enc:v1:deadbeef:AAAAAAAAAAAAAAAAAAAAAA==";
        String unknownKeyModel = new CredentialEncryption(key('c'), "")
                .encrypt("model-secret", CredentialAad.aiModel("1"));
        when(jdbcTemplate.queryForList(contains("SELECT id, source_key"))).thenReturn(List.of(
                Map.of("id", 10L, "source_key", "booking", "purpose", "invoke",
                        "secret_ciphertext", badSource)));
        when(jdbcTemplate.queryForList(contains("SELECT id, name, api_key"))).thenReturn(List.of(
                Map.of("id", 1L, "name", "主模型", "api_key", unknownKeyModel)));
        when(jdbcTemplate.queryForList(contains("SELECT secret_ciphertext"), eq(String.class))).thenReturn(List.of(badSource));
        when(jdbcTemplate.queryForList(contains("SELECT api_key FROM ai_model_config"), eq(String.class)))
                .thenReturn(List.of(unknownKeyModel));

        CredentialReencryptService.Report report = service.reencryptAll();

        assertThat(report.reencryptedSourceCredentials()).isZero();
        assertThat(report.reencryptedModelKeys()).isZero();
        assertThat(report.failures()).isEqualTo(2);
        assertThat(report.remainingNonCurrent()).isEqualTo(2);
        verify(jdbcTemplate, never()).update(anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void reencryptsPerUserTokenAndRefreshTokenWithBoundAad() {
        String tokenAad = CredentialAad.userToken("iot", 42L);
        String refreshAad = CredentialAad.userRefreshToken("iot", 42L);
        String oldToken = oldEncryption.encrypt("personal-token", tokenAad);
        String oldRefresh = oldEncryption.encrypt("refresh-token", refreshAad);

        when(jdbcTemplate.queryForList(contains("SELECT id, user_id, source_key"))).thenReturn(List.of(
                Map.of("id", 5L, "user_id", 42L, "source_key", "iot",
                        "token_ciphertext", oldToken, "refresh_token_ciphertext", oldRefresh)));
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("FROM user_token"),
                eq(String.class))).thenReturn(List.of());
        List<List<Object>> updates = new ArrayList<>();
        when(jdbcTemplate.update(anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(invocation -> {
                    updates.add(Arrays.asList(invocation.getArguments()));
                    return 1;
                });

        CredentialReencryptService.Report report = service.reencryptAll();

        assertThat(report.reencryptedUserTokens()).isEqualTo(2);
        assertThat(report.failures()).isZero();
        assertThat(updates).hasSize(2);
        assertThat((String) updates.get(0).get(0)).contains("UPDATE user_token SET token_ciphertext");
        assertThat(encryption.decrypt((String) updates.get(0).get(1), tokenAad))
                .isEqualTo("personal-token");
        assertThat((String) updates.get(1).get(0)).contains("UPDATE user_token SET refresh_token_ciphertext");
        assertThat(encryption.decrypt((String) updates.get(1).get(1), refreshAad))
                .isEqualTo("refresh-token");
    }

    @Test
    void userTokenDecryptFailureIsCountedAndSkipped() {
        when(jdbcTemplate.queryForList(contains("SELECT id, user_id, source_key"))).thenReturn(List.of(
                Map.of("id", 5L, "user_id", 42L, "source_key", "iot",
                        "token_ciphertext", "enc:v1:deadbeef:AAAA")));
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("FROM user_token"),
                eq(String.class))).thenReturn(List.of());
        when(jdbcTemplate.queryForList(contains("SELECT token_ciphertext"), eq(String.class)))
                .thenReturn(List.of("enc:v1:deadbeef:AAAA"));
        when(jdbcTemplate.queryForList(contains("SELECT refresh_token_ciphertext"), eq(String.class)))
                .thenReturn(List.of());

        CredentialReencryptService.Report report = service.reencryptAll();

        assertThat(report.reencryptedUserTokens()).isZero();
        assertThat(report.failures()).isEqualTo(1);
        assertThat(report.remainingNonCurrent()).isEqualTo(1);
    }
}
