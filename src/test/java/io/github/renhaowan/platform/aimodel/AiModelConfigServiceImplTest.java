package io.github.renhaowan.platform.aimodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelConfig;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelView;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.SaveCommand;
import io.github.renhaowan.platform.aimodel.entity.AiModelConfig;
import io.github.renhaowan.platform.aimodel.impl.AiModelConfigServiceImpl;
import io.github.renhaowan.platform.aimodel.mapper.AiModelConfigMapper;
import io.github.renhaowan.platform.common.credential.CredentialAad;
import io.github.renhaowan.platform.common.credential.CredentialEncryption;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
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
    void chatCandidatesKeepOnlyEnabledCompleteRowsInQueryOrder() {
        List<AiModelConfig> rows = List.of(
                row(1, "主模型", encrypted(1, "k1"), 10, 1),
                row(2, "停用", encrypted(2, "k2"), 20, 0),
                row(3, "无密钥", "", 30, 1),
                row(4, "坏密钥", "enc:v1:deadbeef:AAAA", 40, 1),
                row(5, "备选", encrypted(5, "k5"), 50, 1));
        when(mapper.selectList(any())).thenReturn(rows);

        List<ModelConfig> candidates = service.chatCandidates();

        assertThat(candidates).extracting(ModelConfig::id).containsExactly(1L, 5L);
        assertThat(candidates.get(0).apiKey()).isEqualTo("k1");
        assertThat(candidates.get(1).name()).isEqualTo("备选");
    }

    @Test
    void createWithApiKeyEncryptsEnablesAndAppendsAtEnd() {
        when(mapper.selectList(any())).thenReturn(List.of(row(1, "已有", encrypted(1, "k"), 20, 1)));
        doAnswer(invocation -> {
            ((AiModelConfig) invocation.getArgument(0)).setId(9L);
            return 1;
        }).when(mapper).insert(any(AiModelConfig.class));

        ModelView view = service.create(new SaveCommand(" 备用 ", " https://backup.example.com/ ",
                " qwen-max ", " new-key ", Map.of("enable_thinking", false)));

        ArgumentCaptor<AiModelConfig> inserted = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper).insert(inserted.capture());
        assertThat(inserted.getValue().getName()).isEqualTo("备用");
        assertThat(inserted.getValue().getBaseUrl()).isEqualTo("https://backup.example.com");
        assertThat(inserted.getValue().getModel()).isEqualTo("qwen-max");
        assertThat(inserted.getValue().getPriority()).isEqualTo(30);
        assertThat(inserted.getValue().getEnabled()).isEqualTo(1);
        assertThat(inserted.getValue().getExtraBody()).contains("enable_thinking");

        ArgumentCaptor<AiModelConfig> updated = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper).updateById(updated.capture());
        assertThat(updated.getValue().getId()).isEqualTo(9L);
        assertThat(updated.getValue().getApiKey()).startsWith("enc:v1:").doesNotContain("new-key");
        assertThat(decrypt(9L, updated.getValue().getApiKey())).isEqualTo("new-key");

        assertThat(view.id()).isEqualTo(9L);
        assertThat(view.apiKeyConfigured()).isTrue();
        assertThat(view.enabled()).isTrue();
    }

    @Test
    void createWithoutApiKeySavesDisabledDraft() {
        when(mapper.selectList(any())).thenReturn(List.of());
        doAnswer(invocation -> {
            ((AiModelConfig) invocation.getArgument(0)).setId(1L);
            return 1;
        }).when(mapper).insert(any(AiModelConfig.class));

        ModelView view = service.create(new SaveCommand("草稿", "https://api.deepseek.com", "deepseek-flash",
                "  ", Map.of()));

        verify(mapper).insert(any(AiModelConfig.class));
        verify(mapper, never()).updateById(any(AiModelConfig.class));
        assertThat(view.enabled()).isFalse();
        assertThat(view.apiKeyConfigured()).isFalse();
        assertThat(view.priority()).isEqualTo(10);
    }

    @Test
    void createRejectsDuplicateNameAndInvalidBaseUrl() {
        when(mapper.selectList(any())).thenReturn(List.of(row(1, "已有", "", 10, 0)));

        assertThatThrownBy(() -> service.create(new SaveCommand("已有", "https://a.com", "m", "k", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("同名");
        assertThatThrownBy(() -> service.create(new SaveCommand("新配置", "api.deepseek.com", "m", "k", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("http://");
        assertThatThrownBy(() -> service.create(new SaveCommand(" ", "https://a.com", "m", "k", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("名称");
    }

    @Test
    void updateKeepsExistingKeyWhenBlankAndPreservesEnabledState() {
        AiModelConfig existing = row(3, "旧名", encrypted(3, "old-key"), 20, 1);
        when(mapper.selectById(3L)).thenReturn(existing);
        when(mapper.selectList(any())).thenReturn(List.of(existing));

        ModelView view = service.update(3L, new SaveCommand("新名", "https://api.deepseek.com/", " deepseek-chat ",
                "  ", Map.of("thinking", Map.of("type", "disabled"))));

        ArgumentCaptor<AiModelConfig> saved = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper).updateById(saved.capture());
        AiModelConfig row = saved.getValue();
        assertThat(row.getName()).isEqualTo("新名");
        assertThat(row.getModel()).isEqualTo("deepseek-chat");
        assertThat(row.getEnabled()).isEqualTo(1);
        assertThat(row.getPriority()).isEqualTo(20);
        assertThat(row.getExtraBody()).contains("thinking");
        assertThat(row.getApiKey()).startsWith("enc:v1:").doesNotContain("old-key");
        assertThat(decrypt(3L, row.getApiKey())).isEqualTo("old-key");
        assertThat(view.name()).isEqualTo("新名");
        assertThat(view.apiKeyConfigured()).isTrue();
    }

    @Test
    void updateWithNewKeySkipsDecryptingBrokenOldCiphertext() {
        AiModelConfig existing = row(4, "坏密钥", "enc:v1:deadbeef:AAAA", 10, 0);
        when(mapper.selectById(4L)).thenReturn(existing);
        when(mapper.selectList(any())).thenReturn(List.of(existing));

        ModelView view = service.update(4L, new SaveCommand("坏密钥", "https://api.deepseek.com", "deepseek-flash",
                "fixed-key", null));

        ArgumentCaptor<AiModelConfig> saved = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper).updateById(saved.capture());
        assertThat(decrypt(4L, saved.getValue().getApiKey())).isEqualTo("fixed-key");
        assertThat(view.apiKeyConfigured()).isTrue();
    }

    @Test
    void updateRejectsDuplicateNameOfAnotherRow() {
        AiModelConfig second = row(2, "B", encrypted(2, "k"), 20, 1);
        when(mapper.selectById(2L)).thenReturn(second);
        when(mapper.selectList(any())).thenReturn(List.of(row(1, "A", encrypted(1, "k"), 10, 1), second));

        assertThatThrownBy(() -> service.update(2L, new SaveCommand("A", "https://x.com", "m", null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("同名");
        verify(mapper, never()).updateById(any(AiModelConfig.class));
    }

    @Test
    void deleteOnlyAllowsDisabledConfig() {
        when(mapper.selectById(1L)).thenReturn(row(1, "A", "", 10, 1));
        when(mapper.selectById(2L)).thenReturn(row(2, "B", "", 20, 0));

        assertThatThrownBy(() -> service.delete(1L))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("停用");

        service.delete(2L);
        verify(mapper).deleteById(2L);
        verify(mapper, never()).deleteById(1L);
    }

    @Test
    void setEnabledRequiresCompleteConfig() {
        when(mapper.selectById(3L)).thenReturn(row(3, "无密钥", "", 10, 0));

        assertThatThrownBy(() -> service.setEnabled(3L, true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不完整");
        verify(mapper, never()).updateById(any(AiModelConfig.class));
    }

    @Test
    void setEnabledWithKeyUpdatesState() {
        when(mapper.selectById(5L)).thenReturn(row(5, "备选", encrypted(5, "k"), 20, 0));

        ModelView view = service.setEnabled(5L, true);

        ArgumentCaptor<AiModelConfig> saved = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper).updateById(saved.capture());
        assertThat(saved.getValue().getEnabled()).isEqualTo(1);
        assertThat(view.enabled()).isTrue();
    }

    @Test
    void reorderAssignsPrioritiesInGivenOrder() {
        List<AiModelConfig> rows = List.of(
                row(1, "A", "", 10, 1),
                row(2, "B", "", 20, 1),
                row(3, "C", "", 30, 0));
        when(mapper.selectList(any())).thenReturn(rows);

        service.reorder(List.of(3L, 1L, 2L));

        ArgumentCaptor<AiModelConfig> saved = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper, times(3)).updateById(saved.capture());
        assertThat(saved.getAllValues()).extracting(AiModelConfig::getId).containsExactly(3L, 1L, 2L);
        assertThat(saved.getAllValues()).extracting(AiModelConfig::getPriority).containsExactly(10, 20, 30);
    }

    @Test
    void reorderRejectsMismatchedIds() {
        when(mapper.selectList(any())).thenReturn(List.of(row(1, "A", "", 10, 1), row(2, "B", "", 20, 1)));

        assertThatThrownBy(() -> service.reorder(List.of(1L)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reorder(List.of(1L, 1L)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reorder(List.of(1L, 3L)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(mapper, never()).updateById(any(AiModelConfig.class));
    }

    @Test
    void requireModelDecryptsKey() {
        when(mapper.selectById(1L)).thenReturn(row(1, "A", encrypted(1, "secret"), 10, 1));

        ModelConfig config = service.requireModel(1L);

        assertThat(config.id()).isEqualTo(1L);
        assertThat(config.name()).isEqualTo("A");
        assertThat(config.apiKey()).isEqualTo("secret");
        assertThat(config.configured()).isTrue();
    }

    @Test
    void historicalPlaintextKeyIsEncryptedInPlaceOnRead() {
        AiModelConfig legacy = row(1, "A", "legacy-plain-key", 10, 1);
        when(mapper.selectById(1L)).thenReturn(legacy);

        ModelConfig config = service.requireModel(1L);

        assertThat(config.apiKey()).isEqualTo("legacy-plain-key");
        ArgumentCaptor<AiModelConfig> saved = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper).updateById(saved.capture());
        assertThat(saved.getValue().getApiKey()).startsWith("enc:v1:").doesNotContain("legacy-plain-key");
        assertThat(decrypt(1L, saved.getValue().getApiKey())).isEqualTo("legacy-plain-key");
    }

    @Test
    void missingOrIncompleteConfigFailsExplicitly() {
        when(mapper.selectById(99L)).thenReturn(null);
        assertThatThrownBy(() -> service.requireModel(99L))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不存在");

        AiModelConfig incomplete = row(1, "A", encrypted(1, "k"), 10, 1);
        incomplete.setBaseUrl("");
        when(mapper.selectById(1L)).thenReturn(incomplete);
        assertThatThrownBy(() -> service.requireModel(1L))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("模型配置不完整");
    }

    @Test
    void brokenKeyFailsRequireModelWithActionableMessage() {
        when(mapper.selectById(1L)).thenReturn(row(1, "A", "enc:v1:deadbeef:AAAA", 10, 1));

        assertThatThrownBy(() -> service.requireModel(1L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("无法解密")
                .hasMessageContaining("重新录入");
    }

    private String encrypted(long id, String plaintext) {
        return encryption.encrypt(plaintext, CredentialAad.aiModel(String.valueOf(id)));
    }

    private String decrypt(long id, String ciphertext) {
        return encryption.decrypt(ciphertext, CredentialAad.aiModel(String.valueOf(id)));
    }

    private static AiModelConfig row(long id, String name, String apiKey, int priority, int enabled) {
        AiModelConfig row = new AiModelConfig();
        row.setId(id);
        row.setName(name);
        row.setBaseUrl("https://api.deepseek.com");
        row.setApiKey(apiKey);
        row.setModel("deepseek-flash");
        row.setExtraBody("{}");
        row.setPriority(priority);
        row.setEnabled(enabled);
        row.setCreatedAt(LocalDateTime.of(2026, 12, 1, 10, 0));
        row.setUpdatedAt(LocalDateTime.of(2026, 12, 20, 10, 0));
        return row;
    }
}
