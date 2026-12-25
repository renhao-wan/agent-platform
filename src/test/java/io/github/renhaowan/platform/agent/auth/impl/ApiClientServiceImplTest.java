package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.CallerDisabledException;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.entity.ApiClient;
import io.github.renhaowan.platform.agent.auth.mapper.ApiClientMapper;
import java.util.List;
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
    @Mock
    private RbacAuditService auditService;

    private ApiClientServiceImpl service() {
        return new ApiClientServiceImpl(clientMapper, new CallerAuthStrategyRegistry(List.of(
                new AccountSessionCallerAuthStrategy(),
                new FeishuEventCallerAuthStrategy(),
                new ClientSecretCallerAuthStrategy())), auditService);
    }

    @Test
    void createReturnsPlaintextSecretOnceAndStoresOnlyItsHash() {
        when(clientMapper.selectById("crm-portal")).thenReturn(null);

        ApiClientService.CreatedClient created = service().create("crm-portal", "CRM 系统");

        ArgumentCaptor<ApiClient> captor = ArgumentCaptor.forClass(ApiClient.class);
        verify(clientMapper).insert(captor.capture());
        ApiClient stored = captor.getValue();
        assertThat(created.secret()).isNotBlank().hasSizeGreaterThanOrEqualTo(40);
        assertThat(stored.getSecretHash()).isNotEqualTo(created.secret());
        assertThat(stored.getSecretHash()).hasSize(64);
        assertThat(stored.getEnabled()).isEqualTo(ApiClient.STATUS_ENABLED);
        assertThat(stored.getAuthType()).isEqualTo(ApiClientService.AUTH_CLIENT_SECRET);
        assertThat(created.client().authType()).isEqualTo(ApiClientService.AUTH_CLIENT_SECRET);
        assertThat(created.client().authTypeLabel()).isEqualTo("调用方密钥");
        assertThat(created.client().secretBased()).isTrue();
        assertThat(created.client().deletable()).isTrue();
        assertThat(created.client().secretConfigured()).isTrue();
    }

    @Test
    void authenticateAcceptsMatchingSecretAndRejectsWrongOne() {
        when(clientMapper.selectById("crm-portal")).thenReturn(null);
        ApiClientService.CreatedClient created = service().create("crm-portal", "CRM 系统");
        ArgumentCaptor<ApiClient> captor = ArgumentCaptor.forClass(ApiClient.class);
        verify(clientMapper).insert(captor.capture());
        ApiClient stored = captor.getValue();
        when(clientMapper.selectById("crm-portal")).thenReturn(stored);

        assertThat(service().authenticate("crm-portal", created.secret())).isTrue();
        assertThat(service().authenticate("crm-portal", created.secret() + "x")).isFalse();
        assertThat(service().authenticate("crm-portal", "")).isFalse();
        assertThat(service().authenticate("unknown", created.secret())).isFalse();
    }

    @Test
    void disabledClientIsServiceUnavailableAndSecretlessClientCannotAuthenticate() {
        ApiClient disabled = new ApiClient();
        disabled.setClientId("crm-portal");
        disabled.setAuthType(ApiClientService.AUTH_CLIENT_SECRET);
        disabled.setEnabled(0);
        disabled.setSecretHash(ClientSecretCallerAuthStrategy.hashSecret("s3cret"));
        when(clientMapper.selectById("crm-portal")).thenReturn(disabled);
        assertThatThrownBy(() -> service().authenticate("crm-portal", "s3cret"))
                .isInstanceOf(CallerDisabledException.class);

        ApiClient console = new ApiClient();
        console.setClientId("console");
        console.setAuthType(ApiClientService.AUTH_ACCOUNT_SESSION);
        console.setEnabled(1);
        console.setSecretHash(ClientSecretCallerAuthStrategy.hashSecret("anything"));
        when(clientMapper.selectById("console")).thenReturn(console);
        assertThat(service().authenticate("console", "anything")).isFalse();
    }

    @Test
    void requireEnabledRejectsMissingOrDisabledCallers() {
        ApiClient console = new ApiClient();
        console.setClientId("console");
        console.setAuthType(ApiClientService.AUTH_ACCOUNT_SESSION);
        console.setEnabled(ApiClient.STATUS_ENABLED);
        when(clientMapper.selectById("console")).thenReturn(console);
        service().requireEnabled("console");

        console.setEnabled(0);
        assertThatThrownBy(() -> service().requireEnabled("console"))
                .isInstanceOf(CallerDisabledException.class);
        assertThatThrownBy(() -> service().requireEnabled("missing"))
                .isInstanceOf(CallerDisabledException.class);
    }

    @Test
    void everyCallerCanBeToggledAndAuditedRegardlessOfAuthType() {
        ApiClient console = new ApiClient();
        console.setClientId(ApiClientService.CONSOLE_CLIENT_ID);
        console.setAuthType(ApiClientService.AUTH_ACCOUNT_SESSION);
        console.setEnabled(ApiClient.STATUS_ENABLED);
        when(clientMapper.selectById("console")).thenReturn(console);

        assertThat(service().setEnabled("console", false)).isTrue();
        assertThat(console.getEnabled()).isZero();
        verify(clientMapper).updateById(console);
        verify(auditService).record(org.mockito.ArgumentMatchers.eq("client.disable"),
                org.mockito.ArgumentMatchers.eq("client"), org.mockito.ArgumentMatchers.eq("console"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(null));

        assertThat(service().setEnabled("console", true)).isTrue();
        assertThat(console.getEnabled()).isEqualTo(ApiClient.STATUS_ENABLED);
        verify(auditService).record(org.mockito.ArgumentMatchers.eq("client.enable"),
                org.mockito.ArgumentMatchers.eq("client"), org.mockito.ArgumentMatchers.eq("console"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(null));

        assertThat(service().setEnabled("missing", false)).isFalse();
    }

    @Test
    void deleteRequiresDisabledCustomClientAndRejectsPlatformManaged() {
        ApiClient console = new ApiClient();
        console.setClientId("console");
        console.setAuthType(ApiClientService.AUTH_ACCOUNT_SESSION);
        console.setEnabled(0);
        when(clientMapper.selectById("console")).thenReturn(console);
        assertThatThrownBy(() -> service().delete("console"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("平台内置");
        verify(clientMapper, never()).deleteById(anyString());

        ApiClient enabled = new ApiClient();
        enabled.setClientId("crm-portal");
        enabled.setAuthType(ApiClientService.AUTH_CLIENT_SECRET);
        enabled.setEnabled(ApiClient.STATUS_ENABLED);
        when(clientMapper.selectById("crm-portal")).thenReturn(enabled);
        assertThatThrownBy(() -> service().delete("crm-portal"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("先停用");

        enabled.setEnabled(0);
        assertThat(service().delete("crm-portal")).isTrue();
        verify(clientMapper).deleteById("crm-portal");
        verify(auditService).record(org.mockito.ArgumentMatchers.eq("client.delete"),
                org.mockito.ArgumentMatchers.eq("client"), org.mockito.ArgumentMatchers.eq("crm-portal"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(null));
        assertThat(service().delete("missing")).isFalse();
    }

    @Test
    void duplicateOrInvalidClientIdIsRejected() {
        when(clientMapper.selectById("crm-portal")).thenReturn(new ApiClient());

        assertThatThrownBy(() -> service().create("crm-portal", "dup"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已存在");
        assertThatThrownBy(() -> service().create("bad id!", "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
