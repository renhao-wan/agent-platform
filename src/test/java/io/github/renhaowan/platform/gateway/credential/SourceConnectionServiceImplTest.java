package io.github.renhaowan.platform.gateway.credential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.common.credential.CredentialAad;
import io.github.renhaowan.platform.common.credential.CredentialEncryption;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.credential.entity.SourceCredential;
import io.github.renhaowan.platform.gateway.credential.impl.SourceConnectionServiceImpl;
import io.github.renhaowan.platform.gateway.credential.mapper.SourceConnectionMapper;
import io.github.renhaowan.platform.gateway.credential.mapper.SourceCredentialMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class SourceConnectionServiceImplTest {

    private static final String TEST_KEY = Base64.getEncoder()
            .encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    private final SourceConnectionMapper connectionMapper = mock(SourceConnectionMapper.class);
    private final SourceCredentialMapper credentialMapper = mock(SourceCredentialMapper.class);
    private final CredentialEncryption encryption = new CredentialEncryption(TEST_KEY, "");
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final SourceConnectionServiceImpl service = new SourceConnectionServiceImpl(
            connectionMapper, credentialMapper, encryption, new ObjectMapper(), events);

    private SourceConnection storedConnection;
    private SourceCredential storedCredential;

    @BeforeEach
    void setUp() {
        storedConnection = null;
        storedCredential = null;
        when(connectionMapper.selectById(any())).thenAnswer(invocation -> storedConnection);
        when(connectionMapper.insert(any(SourceConnection.class))).thenAnswer(invocation -> {
            storedConnection = invocation.getArgument(0);
            return 1;
        });
        when(credentialMapper.selectOne(any())).thenAnswer(invocation -> storedCredential);
        when(credentialMapper.insert(any(SourceCredential.class))).thenAnswer(invocation -> {
            SourceCredential row = invocation.getArgument(0);
            row.setId(1L);
            storedCredential = row;
            return 1;
        });
        when(credentialMapper.updateById(any(SourceCredential.class))).thenAnswer(invocation -> {
            storedCredential = invocation.getArgument(0);
            return 1;
        });
        doAnswer(invocation -> {
            storedCredential = null;
            return 1;
        }).when(credentialMapper).deleteById(org.mockito.ArgumentMatchers.<java.io.Serializable>any());
    }

    @Test
    void saveCredentialEncryptsSecretAndOnlyExposesPublicConfigInSummary() {
        service.saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE, "static-header",
                Map.of("headerName", "X-Service-Key"), Map.of("headerValue", "super-secret"));

        assertThat(storedCredential.getSecretCiphertext()).startsWith("enc:v1:")
                .doesNotContain("super-secret");
        assertThat(storedCredential.getPublicConfig()).contains("X-Service-Key").doesNotContain("super-secret");
        assertThat(storedCredential.getCredentialVersion()).isEqualTo(1L);

        SourceConnectionService.CredentialSummary summary =
                service.credentialSummary("booking", SourceConnectionService.PURPOSE_INVOKE).orElseThrow();
        assertThat(summary.strategyType()).isEqualTo("static-header");
        assertThat(summary.publicConfig()).containsEntry("headerName", "X-Service-Key");
        assertThat(summary.secretConfigured()).isTrue();
        assertThat(summary.toString()).doesNotContain("super-secret");
        assertThat(summary.publicConfig().toString()).doesNotContain("super-secret");
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue()).isInstanceOf(SourceCredentialChangedEvent.class);
        assertThat(((SourceCredentialChangedEvent) event.getValue()).version()).isEqualTo(1L);
    }

    @Test
    void nullSecretKeepsOldCiphertextAndEmptyMapClearsItWithVersionIncrement() {
        service.saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE, "static-header",
                Map.of("headerName", "X-Service-Key"), Map.of("headerValue", "super-secret"));
        String firstCiphertext = storedCredential.getSecretCiphertext();

        service.saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE, "static-header",
                Map.of("headerName", "X-Other-Key"), null);
        assertThat(storedCredential.getSecretCiphertext()).isEqualTo(firstCiphertext);
        assertThat(storedCredential.getPublicConfig()).contains("X-Other-Key");
        assertThat(storedCredential.getCredentialVersion()).isEqualTo(2L);

        service.saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE, "none",
                Map.of(), Map.of());
        assertThat(storedCredential.getSecretCiphertext()).isNull();
        assertThat(storedCredential.getCredentialVersion()).isEqualTo(3L);
    }

    @Test
    void resolveCredentialReturnsDecryptedConfigForRuntimeUse() {
        service.saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE, "static-header",
                Map.of("headerName", "X-Service-Key"), Map.of("headerValue", "super-secret"));

        SourceConnectionService.ResolvedCredential resolved =
                service.resolveCredential("booking", SourceConnectionService.PURPOSE_INVOKE).orElseThrow();

        assertThat(resolved.strategyType()).isEqualTo("static-header");
        assertThat(resolved.publicConfig()).containsEntry("headerName", "X-Service-Key");
        assertThat(resolved.secretConfig()).containsEntry("headerValue", "super-secret");
    }

    @Test
    void inspectCredentialDistinguishesMissingAndOk() {
        assertThat(service.inspectCredential("booking", SourceConnectionService.PURPOSE_INVOKE).state())
                .isEqualTo(SourceConnectionService.CredentialInspection.State.MISSING);
        assertThat(service.inspectCredential("booking", SourceConnectionService.PURPOSE_INVOKE).summary()).isNull();

        service.saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE, "static-header",
                Map.of("headerName", "X-Service-Key"), Map.of("headerValue", "super-secret"));

        SourceConnectionService.CredentialInspection inspection =
                service.inspectCredential("booking", SourceConnectionService.PURPOSE_INVOKE);
        assertThat(inspection.state()).isEqualTo(SourceConnectionService.CredentialInspection.State.OK);
        assertThat(inspection.summary().strategyType()).isEqualTo("static-header");
        assertThat(inspection.summary().secretConfigured()).isTrue();
        assertThat(inspection.toString()).doesNotContain("super-secret");
    }

    @Test
    void undecryptableSecretFailsClosedWithSafeMessage() {
        service.saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE, "static-header",
                Map.of("headerName", "X-Service-Key"), Map.of("headerValue", "super-secret"));
        // 用不同 AAD 加密的密文模拟"密文被跨来源搬用/密钥不匹配"
        storedCredential.setSecretCiphertext(encryption.encrypt("other",
                CredentialAad.sourceCredential("expense", SourceConnectionService.PURPOSE_INVOKE)));

        assertThatThrownBy(() -> service.resolveCredential("booking", SourceConnectionService.PURPOSE_INVOKE))
                .isInstanceOf(CredentialUnavailableException.class)
                .hasMessage("凭证无法解密")
                .hasMessageNotContaining("other")
                .hasMessageNotContaining(storedCredential.getSecretCiphertext());
        assertThat(service.inspectCredential("booking", SourceConnectionService.PURPOSE_INVOKE).state())
                .isEqualTo(SourceConnectionService.CredentialInspection.State.CORRUPTED);
    }

    @Test
    void corruptedPublicConfigFailsClosed() {
        service.saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE, "static-header",
                Map.of("headerName", "X-Service-Key"), Map.of("headerValue", "super-secret"));
        storedCredential.setPublicConfig("{not-json");

        assertThatThrownBy(() -> service.resolveCredential("booking", SourceConnectionService.PURPOSE_INVOKE))
                .isInstanceOf(CredentialUnavailableException.class)
                .hasMessage("凭证配置损坏");
        assertThatThrownBy(() -> service.credentialSummary("booking", SourceConnectionService.PURPOSE_INVOKE))
                .isInstanceOf(CredentialUnavailableException.class)
                .hasMessage("凭证配置损坏");
        assertThat(service.inspectCredential("booking", SourceConnectionService.PURPOSE_INVOKE).state())
                .isEqualTo(SourceConnectionService.CredentialInspection.State.CORRUPTED);
    }

    @Test
    void deleteCredentialPublishesVersionZeroAndRemovesRow() {
        service.saveCredential("booking", SourceConnectionService.PURPOSE_CONTRACT_FETCH, "static-header",
                Map.of("headerName", "X-Fetch-Key"), Map.of("headerValue", "fetch-secret"));

        service.deleteCredential("booking", SourceConnectionService.PURPOSE_CONTRACT_FETCH);

        assertThat(storedCredential).isNull();
        assertThat(service.credentialSummary("booking", SourceConnectionService.PURPOSE_CONTRACT_FETCH)).isEmpty();
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, org.mockito.Mockito.times(2)).publishEvent(captor.capture());
        SourceCredentialChangedEvent last = (SourceCredentialChangedEvent) captor.getAllValues().get(1);
        assertThat(last.version()).isZero();
    }

    @Test
    void purgeForSourceDeletesAllCredentialsAndConnectionAndInvalidatesTokens() {
        service.saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE, "static-header",
                Map.of("headerName", "X-Service-Key"), Map.of("headerValue", "super-secret"));
        org.mockito.Mockito.clearInvocations(events);

        service.purgeForSource("booking");

        verify(credentialMapper).delete(any());
        verify(connectionMapper).deleteById("booking");
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue()).isInstanceOf(SourceCredentialChangedEvent.class);
        SourceCredentialChangedEvent changed = (SourceCredentialChangedEvent) event.getValue();
        assertThat(changed.sourceKey()).isEqualTo("booking");
        assertThat(changed.purpose()).isEqualTo("*");
        assertThat(changed.version()).isZero();
    }

    @Test
    void saveConnectionFillsDefaultsForMissingHeaderAndFetchMode() {
        SourceConnection connection = new SourceConnection();
        connection.setSourceKey("booking");
        connection.setIdentityMode(SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT);

        service.saveConnection(connection);

        assertThat(storedConnection).isNotNull();
        assertThat(storedConnection.getOnBehalfHeaderName())
                .isEqualTo(SourceConnectionService.DEFAULT_ON_BEHALF_HEADER);
        assertThat(storedConnection.getContractFetchMode()).isEqualTo(SourceConnectionService.FETCH_NONE);
        assertThat(storedConnection.getUpdatedAt()).isNotNull();
    }
}
