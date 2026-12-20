package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.entity.ApiClient;
import io.github.renhaowan.platform.agent.auth.mapper.ApiClientMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 调用方凭证：随机密钥生成 + 摘要落库 + 常量时间校验 + 停用即拒绝。 */
@ExtendWith(MockitoExtension.class)
class ApiClientServiceImplTest {

    @Mock
    private ApiClientMapper clientMapper;

    private ApiClientServiceImpl service() {
        return new ApiClientServiceImpl(clientMapper);
    }

    @Test
    void createReturnsPlaintextSecretOnceAndStoresOnlyItsHash() {
        when(clientMapper.selectById("feishu")).thenReturn(null);

        ApiClientService.CreatedClient created = service().create("feishu", "飞书适配器");

        ArgumentCaptor<ApiClient> captor = ArgumentCaptor.forClass(ApiClient.class);
        verify(clientMapper).insert(captor.capture());
        ApiClient stored = captor.getValue();
        assertThat(created.secret()).isNotBlank().hasSizeGreaterThanOrEqualTo(40);
        assertThat(stored.getSecretHash()).isNotEqualTo(created.secret());
        assertThat(stored.getSecretHash()).hasSize(64);
        assertThat(stored.getEnabled()).isEqualTo(ApiClient.STATUS_ENABLED);
        assertThat(created.client().secretConfigured()).isTrue();
    }

    @Test
    void authenticateAcceptsMatchingSecretAndRejectsWrongOne() {
        when(clientMapper.selectById("feishu")).thenReturn(null);
        ApiClientService.CreatedClient created = service().create("feishu", "飞书适配器");
        ArgumentCaptor<ApiClient> captor = ArgumentCaptor.forClass(ApiClient.class);
        verify(clientMapper).insert(captor.capture());
        ApiClient stored = captor.getValue();
        when(clientMapper.selectById("feishu")).thenReturn(stored);

        assertThat(service().authenticate("feishu", created.secret())).isTrue();
        assertThat(service().authenticate("feishu", created.secret() + "x")).isFalse();
        assertThat(service().authenticate("feishu", "")).isFalse();
        assertThat(service().authenticate("unknown", created.secret())).isFalse();
    }

    @Test
    void disabledOrSecretlessClientCannotAuthenticate() {
        ApiClient disabled = new ApiClient();
        disabled.setClientId("feishu");
        disabled.setEnabled(0);
        disabled.setSecretHash(ApiClientServiceImpl.hashSecret("s3cret"));
        when(clientMapper.selectById("feishu")).thenReturn(disabled);
        assertThat(service().authenticate("feishu", "s3cret")).isFalse();

        ApiClient console = new ApiClient();
        console.setClientId("console");
        console.setEnabled(1);
        console.setSecretHash(null);
        when(clientMapper.selectById("console")).thenReturn(console);
        assertThat(service().authenticate("console", "anything")).isFalse();
    }

    @Test
    void consoleClientCannotBeDisabled() {
        ApiClient console = new ApiClient();
        console.setClientId(ApiClientService.CONSOLE_CLIENT_ID);
        console.setEnabled(ApiClient.STATUS_ENABLED);
        when(clientMapper.selectById("console")).thenReturn(console);

        assertThatThrownBy(() -> service().setEnabled("console", false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("console");
        verify(clientMapper, never()).updateById(any(ApiClient.class));
    }

    @Test
    void duplicateOrInvalidClientIdIsRejected() {
        when(clientMapper.selectById("feishu")).thenReturn(new ApiClient());

        assertThatThrownBy(() -> service().create("feishu", "dup"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已存在");
        assertThatThrownBy(() -> service().create("bad id!", "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
