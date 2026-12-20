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
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AiModelConfigServiceImplTest {

    private final AiModelConfigMapper mapper = mock(AiModelConfigMapper.class);
    private final AiModelConfigServiceImpl service = new AiModelConfigServiceImpl(mapper);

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
        AiModelConfig row = row("chat", "https://api.deepseek.com", "old-key", "deepseek-flash");
        when(mapper.selectById("chat")).thenReturn(row);

        service.chat();
        service.chat();

        verify(mapper, times(1)).selectById("chat");
    }

    @Test
    void blankApiKeyKeepsExistingSecretAndNormalizesBaseUrl() {
        AiModelConfig existing = row("chat", "https://api.deepseek.com", "old-key", "deepseek-flash");
        when(mapper.selectById("chat")).thenReturn(existing);

        ModelView view = service.update("chat",
                new UpdateCommand(" https://api.deepseek.com/ ", " deepseek-chat ", "  "));

        ArgumentCaptor<AiModelConfig> saved = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper).updateById(saved.capture());
        assertThat(saved.getValue().getApiKey()).isEqualTo("old-key");
        assertThat(saved.getValue().getBaseUrl()).isEqualTo("https://api.deepseek.com");
        assertThat(saved.getValue().getModel()).isEqualTo("deepseek-chat");
        assertThat(view.apiKeyConfigured()).isTrue();
        assertThat(view.baseUrl()).isEqualTo("https://api.deepseek.com");
        assertThat(service.chat().model()).isEqualTo("deepseek-chat");
        assertThat(service.chat().apiKey()).isEqualTo("old-key");
    }

    @Test
    void providedApiKeyReplacesSecret() {
        AiModelConfig existing = row("embedding", "https://api.siliconflow.cn", "old-key", "BAAI/bge-m3");
        when(mapper.selectById("embedding")).thenReturn(existing);

        ModelView view = service.update("embedding",
                new UpdateCommand("https://api.siliconflow.cn", "BAAI/bge-m3", " new-key "));

        ArgumentCaptor<AiModelConfig> saved = ArgumentCaptor.forClass(AiModelConfig.class);
        verify(mapper).updateById(saved.capture());
        assertThat(saved.getValue().getApiKey()).isEqualTo("new-key");
        assertThat(view.apiKeyConfigured()).isTrue();
        assertThat(service.embedding().apiKey()).isEqualTo("new-key");
    }

    @Test
    void missingRowIsInsertedOnUpdate() {
        when(mapper.selectById("chat")).thenReturn(null);

        service.update("chat", new UpdateCommand("https://api.deepseek.com", "deepseek-flash", "k"));

        verify(mapper).insert(any(AiModelConfig.class));
    }

    @Test
    void rejectsUnknownCapabilityOrInvalidBaseUrl() {
        assertThatThrownBy(() -> service.update("rerank", new UpdateCommand("https://x", "m", "k")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未知模型能力");
        when(mapper.selectById("chat")).thenReturn(null);
        assertThatThrownBy(() -> service.update("chat", new UpdateCommand("api.deepseek.com", "m", "k")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("http://");
    }

    private static AiModelConfig row(String capability, String baseUrl, String apiKey, String model) {
        AiModelConfig row = new AiModelConfig();
        row.setCapability(capability);
        row.setBaseUrl(baseUrl);
        row.setApiKey(apiKey);
        row.setModel(model);
        return row;
    }
}
