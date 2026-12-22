package io.github.renhaowan.platform.aimodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelConfig;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelView;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.UpdateCommand;
import io.github.renhaowan.platform.aimodel.entity.AiModelConfig;
import io.github.renhaowan.platform.aimodel.impl.AiModelConfigServiceImpl;
import io.github.renhaowan.platform.aimodel.mapper.AiModelConfigMapper;
import io.github.renhaowan.platform.common.credential.CredentialAad;
import io.github.renhaowan.platform.common.credential.CredentialEncryption;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AiModelConfigServiceImplTest {

    private static final String TEST_KEY = Base64.getEncoder()
            .encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    private final AiModelConfigMapper mapper = mock(AiModelConfigMapper.class);
    private final CredentialEncryption encryption = new CredentialEncryption(TEST_KEY, "");
    private final AiModelConfigServiceImpl service = new AiModelConfigServiceImpl(mapper, encryption);

    @Test
    void missingRowFallsBackToDefaultsWithoutKey() {
        when(mapper.selectById("chat")).thenReturn(null);

        ModelConfig config = service.chat();

        assertThat(config.baseUrl()).isEqualTo("https://api.deepseek.com");
        assertThat(config.model()).isEqualTo("deepseek-flash");
        assertThat(config.apiKey()).isEmpty();
        assertThat(config.configured()).isFalse();
    }

    @Test
    void configIsCachedUntilUpdated() {
        AiModelConfig row = row("chat", "https://api.deepseek.com", encrypted("old-key"), "deepseek-flash");
        when(mapper.selectById("chat")).thenReturn(row);

        service.chat();
        service.chat();

        verify(mapper, times(1)).selectById("chat");
    }

    @Test
    void blankApiKeyKeepsExistingSecretAndNormalizesBaseUrl() {
        AiModelConfig existing = row("chat", "https://api.deepseek.com", encrypted("old-key"), "deepseek-flash");
        when(mapper.selectById("chat")).thenReturn(existing);

        ModelView view = service.update("chat",
                new UpdateCommand(" https://api.deepseek.com/ ", " deepseek-chat ", "  ", java.util.Map.of()));

        AiModelConfig saved = lastUpdated();
        assertThat(saved.getApiKey()).isNotEqualTo("old-key").startsWith("enc:v1:");
        assertThat(decrypt(saved.getApiKey())).isEqualTo("old-key");
        assertThat(saved.getBaseUrl()).isEqualTo("https://api.deepseek.com");
        assertThat(saved.getModel()).isEqualTo("deepseek-chat");
        assertThat(view.apiKeyConfigured()).isTrue();
        assertThat(view.baseUrl()).isEqualTo("https://api.deepseek.com");
        assertThat(service.chat().model()).isEqualTo("deepseek-chat");
        assertThat(service.chat().apiKey()).isEqualTo("old-key");
    }

    @Test
    void providedApiKeyReplacesSecretWithCiphertext() {
        AiModelConfig existing = row("chat", "https://api.deepseek.com", encrypted("old-key"), "deepseek-flash");
        when(mapper.selectById("chat")).thenReturn(existing);

        ModelView view = service.update("chat",
                new UpdateCommand("https://api.deepseek.com", "deepseek-chat", " new-key ", java.util.Map.of()));

        AiModelConfig saved = lastUpdated();
        assertThat(saved.getApiKey()).isNotEqualTo("new-key").startsWith("enc:v1:");
        assertThat(decrypt(saved.getApiKey())).isEqualTo("new-key");
        assertThat(view.apiKeyConfigured()).isTrue();
        assertThat(service.chat().apiKey()).isEqualTo("new-key");
    }

    @Test
    void historicalPlaintextKeyIsEncryptedInPlaceOnRead() {
        AiModelConfig legacy = row("chat", "https://api.deepseek.com", "legacy-plain-key", "deepseek-flash");
        when(mapper.selectById("chat")).thenReturn(legacy);

        ModelConfig config = service.chat();

        assertThat(config.apiKey()).isEqualTo("legacy-plain-key");
        AiModelConfig saved = lastUpdated();
        assertThat(saved.getApiKey()).isNotEqualTo("legacy-plain-key").startsWith("enc:v1:");
        assertThat(decrypt(saved.getApiKey())).isEqualTo("legacy-plain-key");
    }

    @Test
    void undecryptableStoredKeyFailsWithActionableMessage() {
        AiModelConfig broken = row("chat", "https://api.deepseek.com",
                "enc:v1:000000000000:AAAAAAAAAAAAAAAAAAAAAA==", "deepseek-flash");
        when(mapper.selectById("chat")).thenReturn(broken);

        assertThatThrownBy(service::chat)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("无法解密")
                .hasMessageContaining("重新录入");
    }

    @Test
    void missingRowIsInsertedOnUpdate() {
        when(mapper.selectById("chat")).thenReturn(null);

        service.update("chat", new UpdateCommand("https://api.deepseek.com", "deepseek-flash", "k", java.util.Map.of()));

        ArgumentCaptor<AiModelConfig> saved = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper).insert(saved.capture());
        assertThat(saved.getValue().getApiKey()).startsWith("enc:v1:");
        assertThat(decrypt(saved.getValue().getApiKey())).isEqualTo("k");
    }

    @Test
    void rejectsUnknownCapabilityOrInvalidBaseUrl() {
        assertThatThrownBy(() -> service.update("rerank", new UpdateCommand("https://x", "m", "k", java.util.Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未知模型能力");
        when(mapper.selectById("chat")).thenReturn(null);
        assertThatThrownBy(() -> service.update("chat", new UpdateCommand("api.deepseek.com", "m", "k", java.util.Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("http://");
    }

    @Test
    void extraBodyIsSavedReturnedAndUsedAtRuntime() {
        when(mapper.selectById("chat")).thenReturn(null);

        ModelView view = service.update("chat", new UpdateCommand(
                "https://api.deepseek.com", "qwen3-max", "k", Map.of("enable_thinking", false)));

        assertThat(view.extraBody()).containsEntry("enable_thinking", false);
        ArgumentCaptor<AiModelConfig> saved = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper).insert(saved.capture());
        assertThat(saved.getValue().getExtraBody()).contains("enable_thinking");
        assertThat(service.chat().extraBody()).containsEntry("enable_thinking", false);
    }

    @Test
    void incompleteStoredRowFailsExplicitlyInsteadOfFallingBackToDefaults() {
        AiModelConfig row = row("chat", "", encrypted("key"), "deepseek-flash");
        when(mapper.selectById("chat")).thenReturn(row);

        assertThatThrownBy(service::chat)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("模型配置不完整");
    }

    private String encrypted(String plaintext) {
        return encryption.encrypt(plaintext, CredentialAad.aiModel("chat"));
    }

    private String decrypt(String ciphertext) {
        return encryption.decrypt(ciphertext, CredentialAad.aiModel("chat"));
    }

    private AiModelConfig lastUpdated() {
        ArgumentCaptor<AiModelConfig> saved = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper, org.mockito.Mockito.atLeastOnce()).updateById(saved.capture());
        List<AiModelConfig> values = saved.getAllValues();
        return values.get(values.size() - 1);
    }

    private static AiModelConfig row(String capability, String baseUrl, String apiKey, String model) {
        AiModelConfig row = new AiModelConfig();
        row.setCapability(capability);
        row.setBaseUrl(baseUrl);
        row.setApiKey(apiKey);
        row.setModel(model);
        row.setExtraBody("{}");
        return row;
    }
}
