package io.github.renhaowan.platform.gateway.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.gateway.GatewayProperties;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.SourceCredentialChangedEvent;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.ForwardProperties;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategyRegistry;
import io.github.renhaowan.platform.gateway.forward.auth.DynamicTokenCache;
import io.github.renhaowan.platform.gateway.forward.auth.FormLoginTokenAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.NoneAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.StaticHeaderAuthStrategy;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.impl.SourceCommandService;
import io.github.renhaowan.platform.gateway.registry.impl.SourceConfigSeedService;
import io.github.renhaowan.platform.gateway.registry.impl.SourceCredentialCoordinator;
import io.github.renhaowan.platform.gateway.registry.impl.SourceLifecycleService;
import io.github.renhaowan.platform.gateway.registry.impl.SourceRegistryServiceImpl;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

/** 来源注册表：配置种子、身份模式与凭证校验、所有权规则、软下线与凭证只入不出。 */
class SourceRegistryServiceTest {

    private final GatewayProperties gatewayProperties = new GatewayProperties();
    private final AgentProperties agentProperties = new AgentProperties();
    private final ToolSourceMapper sourceMapper = mock(ToolSourceMapper.class);
    private final ToolRegistryService registryService = mock(ToolRegistryService.class);
    private final SourceConnectionService connectionService = mock(SourceConnectionService.class);
    private final SourcePurgeService purgeService = mock(SourcePurgeService.class);
    private final AuthStrategyRegistry strategyRegistry = new AuthStrategyRegistry(List.of(
            new NoneAuthStrategy(), new StaticHeaderAuthStrategy(),
            new FormLoginTokenAuthStrategy(new ForwardProperties(), new DynamicTokenCache())));
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);

    @BeforeEach
    void setUp() {
        agentProperties.setGatewayId("gw1");
        when(sourceMapper.selectList(any())).thenReturn(List.of());
        when(connectionService.inspectCredential(anyString(), anyString()))
                .thenReturn(SourceConnectionService.CredentialInspection.missing());
    }

    private SourceRegistryService service() {
        SourceLifecycleService lifecycle = new SourceLifecycleService(
                sourceMapper, agentProperties, registryService, events);
        SourceCredentialCoordinator credentials =
                new SourceCredentialCoordinator(connectionService, strategyRegistry);
        SourceCommandService commands =
                new SourceCommandService(sourceMapper, connectionService, credentials, lifecycle);
        SourceConfigSeedService seed =
                new SourceConfigSeedService(gatewayProperties, sourceMapper, connectionService, lifecycle);
        return new SourceRegistryServiceImpl(seed, commands, sourceMapper, purgeService);
    }

    private GatewayProperties.Source configSource(String id, String url) {
        GatewayProperties.Source source = new GatewayProperties.Source();
        source.setId(id);
        source.setUrl(url);
        source.setServiceKeyName("X-Service-Key");
        source.setServiceKeyValue("config-key");
        return source;
    }

    private ToolSource row(String key, String origin) {
        ToolSource row = new ToolSource();
        row.setSourceKey(key);
        row.setGatewayId("gw1");
        row.setContractUrl("http://old.local/openapi.json");
        row.setOrigin(origin);
        row.setEnabled(1);
        row.setStatus(ToolSource.STATUS_OK);
        return row;
    }

    private static SourceRegistryService.CredentialCommand staticCredential(String headerName, String value) {
        return new SourceRegistryService.CredentialCommand("static-header",
                Map.of("headerName", headerName), Map.of("headerValue", value));
    }

    private static SourceRegistryService.SourceCommand createCommand(String key, String url) {
        return new SourceRegistryService.SourceCommand(key, url, null, true,
                SourceConnectionService.IDENTITY_DELEGATION_HEADER, null,
                SourceConnectionService.FETCH_NONE,
                staticCredential("X-Service-Key", "secret"), null, null, null, null, null, null);
    }

    private static SourceRegistryService.SourceCommand updateCommand(String key, String url,
                                                                     String baseUrl, Boolean enabled) {
        return new SourceRegistryService.SourceCommand(key, url, baseUrl, enabled,
                null, null, null, null, null, null, null, null, null, null);
    }

    private List<ToolSource> captureUpdates() {
        List<ToolSource> updated = new ArrayList<>();
        when(sourceMapper.updateById(any(ToolSource.class))).thenAnswer(invocation -> {
            updated.add(invocation.getArgument(0));
            return 1;
        });
        return updated;
    }

    private SourceConnection captureSavedConnection() {
        ArgumentCaptor<SourceConnection> captor = ArgumentCaptor.forClass(SourceConnection.class);
        verify(connectionService).saveConnection(captor.capture());
        return captor.getValue();
    }

    @Test
    void nonDuplicateInsertFailurePropagatesInsteadOfBeingReportedAsConflict() {
        when(sourceMapper.insert(any(ToolSource.class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));

        assertThatThrownBy(() -> service().create(createCommand("demo", "http://demo.local/openapi.json")))
                .isInstanceOf(org.springframework.dao.DataAccessException.class)
                .hasMessageContaining("db down");
    }

    @Test
    void seedingInsertsConfiguredSourcesAndSeedsDefaultConnectionAndCredential() {
        gatewayProperties.setSources(List.of(configSource("booking", "http://booking.local/openapi.json")));
        List<ToolSource> inserted = new ArrayList<>();
        when(sourceMapper.insert(any(ToolSource.class))).thenAnswer(invocation -> {
            inserted.add(invocation.getArgument(0));
            return 1;
        });

        service().seedFromConfig();

        assertThat(inserted).hasSize(1);
        ToolSource source = inserted.get(0);
        assertThat(source.getSourceKey()).isEqualTo("booking");
        assertThat(source.getOrigin()).isEqualTo(ToolSource.ORIGIN_CONFIG);
        assertThat(source.getEnabled()).isEqualTo(1);

        SourceConnection connection = captureSavedConnection();
        assertThat(connection.getSourceKey()).isEqualTo("booking");
        assertThat(connection.getIdentityMode()).isEqualTo(SourceConnectionService.IDENTITY_DELEGATION_HEADER);
        assertThat(connection.getOnBehalfHeaderName()).isEqualTo(SourceConnectionService.DEFAULT_ON_BEHALF_HEADER);
        assertThat(connection.getContractFetchMode()).isEqualTo(SourceConnectionService.FETCH_NONE);
        verify(connectionService).saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE,
                "static-header", Map.of("headerName", "X-Service-Key"),
                Map.of("headerValue", "config-key"));
    }

    @Test
    void seedingPersistsConfiguredIdentityModeFetchModeAndCredentialStrategy() {
        GatewayProperties.Source configured = configSource("booking", "http://booking.local/openapi.json");
        configured.setIdentityMode("shared-service-account");
        configured.setOnBehalfHeaderName("X-User-Id");
        configured.setContractFetchMode("reuse");
        configured.setAuthType("none");
        gatewayProperties.setSources(List.of(configured));
        when(sourceMapper.insert(any(ToolSource.class))).thenReturn(1);

        service().seedFromConfig();

        SourceConnection connection = captureSavedConnection();
        assertThat(connection.getIdentityMode()).isEqualTo(SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT);
        assertThat(connection.getOnBehalfHeaderName()).isEqualTo("X-User-Id");
        assertThat(connection.getContractFetchMode()).isEqualTo(SourceConnectionService.FETCH_REUSE);
        verify(connectionService).saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE,
                "none", Map.of(), Map.of());
    }

    @Test
    void seedingPersistsDedicatedContractFetchCredential() {
        GatewayProperties.Source configured = configSource("booking", "http://booking.local/openapi.json");
        configured.setContractFetchMode("dedicated");
        configured.setContractFetchAuthType("static-header");
        configured.setContractFetchServiceKeyName("X-Fetch-Key");
        configured.setContractFetchServiceKeyValue("fetch-secret");
        gatewayProperties.setSources(List.of(configured));
        when(sourceMapper.insert(any(ToolSource.class))).thenReturn(1);

        service().seedFromConfig();

        verify(connectionService).saveCredential("booking", SourceConnectionService.PURPOSE_CONTRACT_FETCH,
                "static-header", Map.of("headerName", "X-Fetch-Key"),
                Map.of("headerValue", "fetch-secret"));
    }

    @Test
    void seedingDoesNotTouchAdminOwnedConnections() {
        GatewayProperties.Source configured = configSource("booking", "http://new.local/openapi.json");
        configured.setIdentityMode("shared-service-account");
        gatewayProperties.setSources(List.of(configured));
        when(sourceMapper.selectList(any())).thenReturn(List.of(row("booking", ToolSource.ORIGIN_ADMIN)));

        service().seedFromConfig();

        verify(connectionService, never()).saveConnection(any());
        verify(connectionService, never()).saveCredential(any(), any(), any(), any(), any());
    }

    @Test
    void seedingRefreshesConfigOwnedSources() {
        gatewayProperties.setSources(List.of(configSource("booking", "http://new.local/openapi.json")));
        when(sourceMapper.selectList(any())).thenReturn(List.of(row("booking", ToolSource.ORIGIN_CONFIG)));
        List<ToolSource> updated = captureUpdates();

        service().seedFromConfig();

        assertThat(updated).hasSize(1);
        assertThat(updated.get(0).getContractUrl()).isEqualTo("http://new.local/openapi.json");
        verify(sourceMapper, never()).insert(any(ToolSource.class));
    }

    @Test
    void seedingNeverOverwritesAdminOwnedSources() {
        gatewayProperties.setSources(List.of(configSource("booking", "http://new.local/openapi.json")));
        when(sourceMapper.selectList(any())).thenReturn(List.of(row("booking", ToolSource.ORIGIN_ADMIN)));

        service().seedFromConfig();

        verify(sourceMapper, never()).insert(any(ToolSource.class));
        verify(sourceMapper, never()).updateById(any(ToolSource.class));
    }

    @Test
    void sourceRemovedFromConfigIsRetiredAndItsToolsOfflined() {
        gatewayProperties.setSources(List.of());
        ToolSource removed = row("expense", ToolSource.ORIGIN_CONFIG);
        removed.setStatus(ToolSource.STATUS_OK);
        when(sourceMapper.selectList(any())).thenReturn(List.of(removed));
        when(registryService.retireSource("gw1", "expense")).thenReturn(3);
        List<ToolSource> updated = captureUpdates();

        service().seedFromConfig();

        assertThat(updated).hasSize(1);
        assertThat(updated.get(0).getStatus()).isEqualTo(ToolSource.STATUS_RETIRED);
        assertThat(updated.get(0).getEnabled()).isZero();
        verify(registryService).retireSource("gw1", "expense");
        verify(events).publishEvent(any(ToolCatalogChangedEvent.class));
    }

    @Test
    void missingOrDuplicateConfigIdFailsFast() {
        gatewayProperties.setSources(List.of(configSource(null, "http://a.local/openapi.json")));
        assertThatThrownBy(() -> service().seedFromConfig())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("id 不能为空");

        gatewayProperties.setSources(List.of(
                configSource("dup", "http://a.local/openapi.json"),
                configSource("dup", "http://b.local/openapi.json")));
        assertThatThrownBy(() -> service().seedFromConfig())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("id 重复");
    }

    @Test
    void createRequiresExplicitIdentityModeCredentialStrategyAndValidatesPerUserTokenConfig() {
        when(sourceMapper.selectById("demo")).thenReturn(null);

        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                null, null, "none", staticCredential("X-Service-Key", "secret"), null, null, null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("身份模式");
        // 每用户令牌模式必须提供校验地址与用户名路径，且不接受来源连接凭证
        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "per-user-token", null, "none", null, null, null, null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("userTokenVerifyUrl");
        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "per-user-token", null, "none", staticCredential("X-Service-Key", "secret"), null,
                null, null, "http://demo.local/me", "data.username", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不配置来源连接凭证");
        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "per-user-token", null, "reuse", null, null,
                null, null, "http://demo.local/me", "data.username", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("none 或 dedicated");
        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "per-user-token", null, "none", null, null,
                null, null, "http://demo.local/me", null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("userTokenUsernameJsonPath");
        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "delegation-header", null, "none", null, null, null, null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("连接凭证不能为空");
        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "delegation-header", null, "none",
                new SourceRegistryService.CredentialCommand("login-bearer", null, null), null, null, null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不支持的策略类型");
        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "delegation-header", null, "dedicated", staticCredential("X-Service-Key", "secret"), null, null, null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("契约拉取凭证");
        verify(sourceMapper, never()).insert(any(ToolSource.class));
    }

    @Test
    void createPerUserTokenSourceStoresTokenConfigWithoutInvokeCredential() {
        when(sourceMapper.selectById("demo")).thenReturn(null);
        when(sourceMapper.insert(any(ToolSource.class))).thenReturn(1);

        service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "per-user-token", null, SourceConnectionService.FETCH_NONE, null, null,
                "X-Personal-Token", "", "http://demo.local/api/me", "data.username", null));

        SourceConnection connection = captureSavedConnection();
        assertThat(connection.getIdentityMode()).isEqualTo(SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        assertThat(connection.getUserTokenHeaderName()).isEqualTo("X-Personal-Token");
        assertThat(connection.getUserTokenPrefix()).isEmpty();
        assertThat(connection.getUserTokenVerifyUrl()).isEqualTo("http://demo.local/api/me");
        assertThat(connection.getUserTokenUsernameJsonPath()).isEqualTo("data.username");
        verify(connectionService, never()).saveCredential(
                eq("demo"), eq(SourceConnectionService.PURPOSE_INVOKE), any(), any(), any());
    }

    @Test
    void createPerUserTokenDefaultsHeaderAndPrefix() {
        when(sourceMapper.selectById("demo")).thenReturn(null);
        when(sourceMapper.insert(any(ToolSource.class))).thenReturn(1);

        service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "per-user-token", null, SourceConnectionService.FETCH_NONE, null, null,
                null, null, "http://demo.local/api/me", "data.username", null));

        SourceConnection connection = captureSavedConnection();
        assertThat(connection.getUserTokenHeaderName()).isEqualTo("Authorization");
        assertThat(connection.getUserTokenPrefix()).isEqualTo("Bearer ");
    }

    @Test
    void createPerUserTokenSourceWithOAuthClientStoresEncryptedSecretSeparately() {
        when(sourceMapper.selectById("demo")).thenReturn(null);
        when(sourceMapper.insert(any(ToolSource.class))).thenReturn(1);

        service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "per-user-token", null, SourceConnectionService.FETCH_NONE, null, null,
                null, null, "http://demo.local/api/me", "data.username",
                new SourceRegistryService.OAuthClientCommand(
                        "https://iot.example.com/oauth/authorize", "https://iot.example.com/oauth/token",
                        "iot-client", "client-secret", "openid profile")));

        verify(connectionService).saveCredential("demo", SourceConnectionService.PURPOSE_OAUTH_CLIENT,
                "oauth2-code",
                Map.of("authorizeUrl", "https://iot.example.com/oauth/authorize",
                        "tokenUrl", "https://iot.example.com/oauth/token",
                        "clientId", "iot-client",
                        "scope", "openid profile"),
                Map.of("clientSecret", "client-secret"));
        verify(connectionService, never()).saveCredential(
                eq("demo"), eq(SourceConnectionService.PURPOSE_INVOKE), any(), any(), any());
    }

    @Test
    void createValidatesOAuthClientConfigAndRejectsItOutsidePerUserTokenMode() {
        when(sourceMapper.selectById("demo")).thenReturn(null);

        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "per-user-token", null, SourceConnectionService.FETCH_NONE, null, null,
                null, null, "http://demo.local/api/me", "data.username",
                new SourceRegistryService.OAuthClientCommand(
                        "http://iot.local/authorize", "http://iot.local/token", "iot-client", null, null))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Client Secret");

        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "per-user-token", null, SourceConnectionService.FETCH_NONE, null, null,
                null, null, "http://demo.local/api/me", "data.username",
                new SourceRegistryService.OAuthClientCommand(
                        "ftp://iot.local/authorize", "http://iot.local/token", "iot-client", "secret", null))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("authorizeUrl");

        assertThatThrownBy(() -> service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                "delegation-header", null, SourceConnectionService.FETCH_NONE,
                staticCredential("X-Service-Key", "secret"), null, null, null, null, null,
                new SourceRegistryService.OAuthClientCommand(
                        "http://iot.local/authorize", "http://iot.local/token", "iot-client", "secret", null))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("只有每用户令牌模式");

        verify(sourceMapper, never()).insert(any(ToolSource.class));
        verify(connectionService, never()).saveCredential(any(), any(), any(), any(), any());
    }

    @Test
    void createPersistsIdentityModeAndCredentialSeparately() {
        when(sourceMapper.selectById("demo")).thenReturn(null);
        when(sourceMapper.insert(any(ToolSource.class))).thenReturn(1);

        ToolSource created = service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                SourceConnectionService.IDENTITY_DELEGATION_HEADER, "X-User-Id",
                SourceConnectionService.FETCH_NONE,
                staticCredential("X-Service-Key", "secret"), null, null, null, null, null, null));

        assertThat(created.getSourceKey()).isEqualTo("demo");
        assertThat(created.getOrigin()).isEqualTo(ToolSource.ORIGIN_ADMIN);
        SourceConnection connection = captureSavedConnection();
        assertThat(connection.getIdentityMode()).isEqualTo(SourceConnectionService.IDENTITY_DELEGATION_HEADER);
        assertThat(connection.getOnBehalfHeaderName()).isEqualTo("X-User-Id");
        verify(connectionService).saveCredential("demo", SourceConnectionService.PURPOSE_INVOKE,
                "static-header", Map.of("headerName", "X-Service-Key"),
                Map.of("headerValue", "secret"));
        verify(connectionService, never()).saveCredential(eq("demo"),
                eq(SourceConnectionService.PURPOSE_CONTRACT_FETCH), any(), any(), any());
    }

    @Test
    void createWithDedicatedFetchStoresSeparateFetchCredential() {
        when(sourceMapper.selectById("demo")).thenReturn(null);
        when(sourceMapper.insert(any(ToolSource.class))).thenReturn(1);

        service().create(new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT, null,
                SourceConnectionService.FETCH_DEDICATED,
                staticCredential("X-Service-Key", "secret"),
                staticCredential("X-Fetch-Key", "fetch-secret"), null, null, null, null, null));

        SourceConnection connection = captureSavedConnection();
        assertThat(connection.getIdentityMode()).isEqualTo(SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT);
        verify(connectionService).saveCredential("demo", SourceConnectionService.PURPOSE_CONTRACT_FETCH,
                "static-header", Map.of("headerName", "X-Fetch-Key"),
                Map.of("headerValue", "fetch-secret"));
    }

    @Test
    void createRejectsDuplicateKey() {
        when(sourceMapper.selectById("booking")).thenReturn(row("booking", ToolSource.ORIGIN_ADMIN));

        assertThatThrownBy(() -> service().create(
                createCommand("booking", "http://booking.local/openapi.json")))
                .isInstanceOf(SourceConflictException.class);
        verify(connectionService, never()).saveCredential(any(), any(), any(), any(), any());
    }

    @Test
    void viewsDisclosePresenceButNeverSecretValues() {
        ToolSource source = row("booking", ToolSource.ORIGIN_ADMIN);
        SourceConnection connection = SourceConnection.defaultFor("booking");
        ContractSyncService.SourceView view = ContractSyncService.SourceView.of(source, connection,
                SourceConnectionService.CredentialInspection.ok(new SourceConnectionService.CredentialSummary(
                        "static-header", Map.of("headerName", "X-Service-Key"), true)), null);

        assertThat(view.invokeCredentialConfigured()).isTrue();
        assertThat(view.invokeStrategyType()).isEqualTo("static-header");
        assertThat(view.invokePublicConfig()).containsEntry("headerName", "X-Service-Key");
        assertThat(view.identityMode()).isEqualTo(SourceConnectionService.IDENTITY_DELEGATION_HEADER);
        assertThat(view.onBehalfHeaderName()).isEqualTo(SourceConnectionService.DEFAULT_ON_BEHALF_HEADER);
        assertThat(view.userTokenHeaderName()).isEqualTo(SourceConnectionService.DEFAULT_USER_TOKEN_HEADER);
        assertThat(view.userTokenPrefix()).isEqualTo(SourceConnectionService.DEFAULT_USER_TOKEN_PREFIX);
        assertThat(view.userTokenOAuth().configured()).isFalse();
        assertThat(view.toString()).doesNotContain("old-key").doesNotContain("secret");
    }

    @Test
    void viewsExposeOAuthPublicConfigAndOnlySecretPresence() {
        ToolSource source = row("iot", ToolSource.ORIGIN_ADMIN);
        SourceConnection connection = SourceConnection.defaultFor("iot");
        connection.setIdentityMode(SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        ContractSyncService.SourceView view = ContractSyncService.SourceView.of(source, connection,
                null, null,
                SourceConnectionService.CredentialInspection.ok(new SourceConnectionService.CredentialSummary(
                        "oauth2-code",
                        Map.of("authorizeUrl", "https://iot.local/authorize",
                                "tokenUrl", "https://iot.local/token",
                                "clientId", "iot-client", "scope", "openid"), true)));

        assertThat(view.userTokenOAuth().configured()).isTrue();
        assertThat(view.userTokenOAuth().authorizeUrl()).isEqualTo("https://iot.local/authorize");
        assertThat(view.userTokenOAuth().clientId()).isEqualTo("iot-client");
        assertThat(view.userTokenOAuth().clientSecretConfigured()).isTrue();
        assertThat(view.toString()).doesNotContain("client-secret").doesNotContain("secretConfig");
    }

    @Test
    void updatePromotesConfigSourceToAdminAndKeepsCredentialWhenOmitted() {
        ToolSource existing = row("booking", ToolSource.ORIGIN_CONFIG);
        when(sourceMapper.selectById("booking")).thenReturn(existing);

        Optional<ToolSource> updated = service().update("booking",
                updateCommand("booking", "http://new.local/openapi.json", "http://base.local", true));

        assertThat(updated).isPresent();
        assertThat(updated.get().getOrigin()).isEqualTo(ToolSource.ORIGIN_ADMIN);
        assertThat(updated.get().getBaseUrl()).isEqualTo("http://base.local");
        verify(connectionService, never()).saveCredential(any(), any(), any(), any(), any());
    }

    @Test
    void updateKeepsExistingConnectionSettingsWhenNotProvided() {
        ToolSource existing = row("booking", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("booking")).thenReturn(existing);
        SourceConnection stored = SourceConnection.defaultFor("booking");
        stored.setIdentityMode(SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT);
        stored.setOnBehalfHeaderName("X-User-Id");
        stored.setContractFetchMode(SourceConnectionService.FETCH_REUSE);
        when(connectionService.findConnection("booking")).thenReturn(Optional.of(stored));

        service().update("booking",
                updateCommand("booking", "http://booking.local/openapi.json", null, true));

        SourceConnection saved = captureSavedConnection();
        assertThat(saved.getIdentityMode()).isEqualTo(SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT);
        assertThat(saved.getOnBehalfHeaderName()).isEqualTo("X-User-Id");
        assertThat(saved.getContractFetchMode()).isEqualTo(SourceConnectionService.FETCH_REUSE);
    }

    @Test
    void updateRequiresFetchCredentialWhenSwitchingToDedicated() {
        ToolSource existing = row("booking", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("booking")).thenReturn(existing);
        when(connectionService.findConnection("booking"))
                .thenReturn(Optional.of(SourceConnection.defaultFor("booking")));
        when(connectionService.inspectCredential("booking", SourceConnectionService.PURPOSE_CONTRACT_FETCH))
                .thenReturn(SourceConnectionService.CredentialInspection.missing());

        assertThatThrownBy(() -> service().update("booking", new SourceRegistryService.SourceCommand(
                "booking", "http://booking.local/openapi.json", null, true,
                null, null, SourceConnectionService.FETCH_DEDICATED, null, null, null, null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dedicated");
    }

    @Test
    void updateWithDedicatedFetchCredentialStoresItSeparately() {
        ToolSource existing = row("booking", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("booking")).thenReturn(existing);
        when(connectionService.findConnection("booking"))
                .thenReturn(Optional.of(SourceConnection.defaultFor("booking")));
        when(connectionService.inspectCredential("booking", SourceConnectionService.PURPOSE_CONTRACT_FETCH))
                .thenReturn(SourceConnectionService.CredentialInspection.missing());

        service().update("booking", new SourceRegistryService.SourceCommand(
                "booking", "http://booking.local/openapi.json", null, true,
                null, null, SourceConnectionService.FETCH_DEDICATED, null,
                staticCredential("X-Fetch-Key", "fetch-secret"), null, null, null, null, null));

        verify(connectionService).saveCredential("booking", SourceConnectionService.PURPOSE_CONTRACT_FETCH,
                "static-header", Map.of("headerName", "X-Fetch-Key"),
                Map.of("headerValue", "fetch-secret"));
        verify(connectionService, never()).deleteCredential(
                "booking", SourceConnectionService.PURPOSE_CONTRACT_FETCH);
    }

    @Test
    void updateToPerUserTokenRequiresTokenConfigAndDropsOldInvokeCredential() {
        ToolSource existing = row("booking", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("booking")).thenReturn(existing);
        when(connectionService.findConnection("booking"))
                .thenReturn(Optional.of(SourceConnection.defaultFor("booking")));

        assertThatThrownBy(() -> service().update("booking", new SourceRegistryService.SourceCommand(
                "booking", "http://booking.local/openapi.json", null, true,
                "per-user-token", null, null, null, null, null, null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("userTokenVerifyUrl");
        verify(connectionService, never()).saveConnection(any());

        service().update("booking", new SourceRegistryService.SourceCommand(
                "booking", "http://booking.local/openapi.json", null, true,
                "per-user-token", null, SourceConnectionService.FETCH_NONE, null, null,
                "Authorization", "Token ", "http://booking.local/me", "data.name", null));

        SourceConnection saved = captureSavedConnection();
        assertThat(saved.getIdentityMode()).isEqualTo(SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        assertThat(saved.getUserTokenPrefix()).isEqualTo("Token ");
        assertThat(saved.getUserTokenVerifyUrl()).isEqualTo("http://booking.local/me");
        assertThat(saved.getUserTokenUsernameJsonPath()).isEqualTo("data.name");
        verify(connectionService).deleteCredential("booking", SourceConnectionService.PURPOSE_INVOKE);
        verify(connectionService, never()).saveCredential(
                eq("booking"), eq(SourceConnectionService.PURPOSE_INVOKE), any(), any(), any());
    }

    @Test
    void updateOAuthClientKeepsExistingSecretWhenOmittedAndDeletesWhenBlank() {
        ToolSource existing = row("iot", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("iot")).thenReturn(existing);
        SourceConnection stored = SourceConnection.defaultFor("iot");
        stored.setIdentityMode(SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        stored.setUserTokenVerifyUrl("http://iot.local/me");
        stored.setUserTokenUsernameJsonPath("data.username");
        when(connectionService.findConnection("iot")).thenReturn(Optional.of(stored));
        when(connectionService.inspectCredential("iot", SourceConnectionService.PURPOSE_OAUTH_CLIENT))
                .thenReturn(SourceConnectionService.CredentialInspection.ok(
                        new SourceConnectionService.CredentialSummary("oauth2-code",
                                Map.of("authorizeUrl", "http://iot.local/authorize",
                                        "tokenUrl", "http://iot.local/token", "clientId", "iot-client"), true)));

        service().update("iot", new SourceRegistryService.SourceCommand(
                "iot", "http://iot.local/openapi.json", null, true,
                "per-user-token", null, SourceConnectionService.FETCH_NONE, null, null,
                null, null, "http://iot.local/me", "data.username",
                new SourceRegistryService.OAuthClientCommand(
                        "http://iot.local/authorize2", "http://iot.local/token2", "iot-client", "", null)));

        verify(connectionService).saveCredential(eq("iot"), eq(SourceConnectionService.PURPOSE_OAUTH_CLIENT),
                eq("oauth2-code"), eq(Map.of("authorizeUrl", "http://iot.local/authorize2",
                        "tokenUrl", "http://iot.local/token2", "clientId", "iot-client")), isNull());

        org.mockito.Mockito.clearInvocations(connectionService);
        service().update("iot", new SourceRegistryService.SourceCommand(
                "iot", "http://iot.local/openapi.json", null, true,
                "per-user-token", null, SourceConnectionService.FETCH_NONE, null, null,
                null, null, "http://iot.local/me", "data.username",
                new SourceRegistryService.OAuthClientCommand("", "", "", "", "")));

        verify(connectionService).deleteCredential("iot", SourceConnectionService.PURPOSE_OAUTH_CLIENT);
        verify(connectionService, never()).saveCredential(
                eq("iot"), eq(SourceConnectionService.PURPOSE_OAUTH_CLIENT), any(), any(), any());
    }

    @Test
    void switchingAwayFromPerUserTokenDeletesOAuthClientConfig() {
        ToolSource existing = row("iot", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("iot")).thenReturn(existing);
        SourceConnection stored = SourceConnection.defaultFor("iot");
        stored.setIdentityMode(SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        stored.setUserTokenVerifyUrl("http://iot.local/me");
        stored.setUserTokenUsernameJsonPath("data.username");
        when(connectionService.findConnection("iot")).thenReturn(Optional.of(stored));

        service().update("iot", new SourceRegistryService.SourceCommand(
                "iot", "http://iot.local/openapi.json", null, true,
                "delegation-header", null, SourceConnectionService.FETCH_NONE,
                staticCredential("X-Service-Key", "new-secret"), null, null, null, null, null, null));

        verify(connectionService).deleteCredential("iot", SourceConnectionService.PURPOSE_OAUTH_CLIENT);
    }

    @Test
    void switchingBackFromPerUserTokenRequiresNewInvokeCredential() {
        ToolSource existing = row("booking", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("booking")).thenReturn(existing);
        SourceConnection stored = SourceConnection.defaultFor("booking");
        stored.setIdentityMode(SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        stored.setUserTokenVerifyUrl("http://booking.local/me");
        stored.setUserTokenUsernameJsonPath("data.name");
        when(connectionService.findConnection("booking")).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service().update("booking", new SourceRegistryService.SourceCommand(
                "booking", "http://booking.local/openapi.json", null, true,
                "delegation-header", null, SourceConnectionService.FETCH_NONE, null, null, null, null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("重新配置连接凭证");

        service().update("booking", new SourceRegistryService.SourceCommand(
                "booking", "http://booking.local/openapi.json", null, true,
                "delegation-header", null, SourceConnectionService.FETCH_NONE,
                staticCredential("X-Service-Key", "new-secret"), null, null, null, null, null, null));
        verify(connectionService).saveCredential(eq("booking"), eq(SourceConnectionService.PURPOSE_INVOKE),
                eq("static-header"), any(), any());
    }

    @Test
    void updateDisablingSourceRetiresItAndOfflinesItsTools() {
        ToolSource existing = row("expense", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("expense")).thenReturn(existing);
        when(registryService.retireSource("gw1", "expense")).thenReturn(2);

        Optional<ToolSource> updated = service().update("expense",
                updateCommand("expense", "http://expense.local/openapi.json", null, false));

        assertThat(updated).isPresent();
        assertThat(updated.get().getEnabled()).isZero();
        assertThat(updated.get().getStatus()).isEqualTo(ToolSource.STATUS_RETIRED);
        verify(registryService).retireSource("gw1", "expense");
        verify(events).publishEvent(any(ToolCatalogChangedEvent.class));
    }

    @Test
    void updateReEnablingRetiredSourceRestoresPendingWithoutRetiringAgain() {
        ToolSource existing = row("expense", ToolSource.ORIGIN_ADMIN);
        existing.setEnabled(0);
        existing.setStatus(ToolSource.STATUS_RETIRED);
        when(sourceMapper.selectById("expense")).thenReturn(existing);

        Optional<ToolSource> updated = service().update("expense",
                updateCommand("expense", "http://expense.local/openapi.json", null, true));

        assertThat(updated).isPresent();
        assertThat(updated.get().getEnabled()).isEqualTo(1);
        assertThat(updated.get().getStatus()).isEqualTo(ToolSource.STATUS_PENDING);
        verify(registryService, never()).retireSource(any(), any());
    }

    @Test
    void retireRejectsConfigManagedSourceButRetiresAdminSource() {
        when(sourceMapper.selectById("booking")).thenReturn(row("booking", ToolSource.ORIGIN_CONFIG));
        when(sourceMapper.selectById("expense")).thenReturn(row("expense", ToolSource.ORIGIN_ADMIN));
        when(registryService.retireSource("gw1", "expense")).thenReturn(2);

        assertThatThrownBy(() -> service().retire("booking"))
                .isInstanceOf(SourceConflictException.class);
        assertThat(service().retire("expense")).isTrue();
        verify(registryService).retireSource("gw1", "expense");
    }

    // ---------- form-login-token 策略配置校验与密钥保持 ----------

    private static Map<String, String> validFormLoginPublic() {
        Map<String, String> publicConfig = new LinkedHashMap<>();
        publicConfig.put(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL, "http://auth.local/login");
        publicConfig.put(FormLoginTokenAuthStrategy.CONFIG_USERNAME, "svc-account");
        publicConfig.put(FormLoginTokenAuthStrategy.CONFIG_TOKEN_JSON_PATH, "data.accessToken");
        return publicConfig;
    }

    private static SourceRegistryService.CredentialCommand formLoginCredential(
            Map<String, String> publicConfig, Map<String, String> secretConfig) {
        return new SourceRegistryService.CredentialCommand(
                FormLoginTokenAuthStrategy.TYPE, publicConfig, secretConfig);
    }

    private static SourceRegistryService.SourceCommand formLoginCreateCommand(
            SourceRegistryService.CredentialCommand invokeCredential) {
        return new SourceRegistryService.SourceCommand(
                "demo", "http://demo.local/openapi.json", null, true,
                SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT, null,
                SourceConnectionService.FETCH_NONE, invokeCredential, null, null, null, null, null, null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void createWithFormLoginTokenNormalizesPublicConfigAndStoresPasswordSeparately() {
        when(sourceMapper.selectById("demo")).thenReturn(null);
        when(sourceMapper.insert(any(ToolSource.class))).thenReturn(1);
        Map<String, String> publicConfig = validFormLoginPublic();
        publicConfig.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL, "http://auth.local/refresh");
        publicConfig.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_JSON_PATH, "data.refreshToken");

        service().create(formLoginCreateCommand(formLoginCredential(publicConfig, Map.of("password", " p@ss "))));

        ArgumentCaptor<Map<String, String>> pubCaptor = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Map<String, String>> secCaptor = ArgumentCaptor.forClass(Map.class);
        verify(connectionService).saveCredential(
                eq("demo"), eq(SourceConnectionService.PURPOSE_INVOKE),
                eq(FormLoginTokenAuthStrategy.TYPE), pubCaptor.capture(), secCaptor.capture());
        Map<String, String> storedPublic = pubCaptor.getValue();
        assertThat(storedPublic)
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL, "http://auth.local/login")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_CONTENT_TYPE,
                        FormLoginTokenAuthStrategy.CONTENT_TYPE_JSON)
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_USERNAME_FIELD, "username")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_PASSWORD_FIELD, "password")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_USERNAME, "svc-account")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_TOKEN_JSON_PATH, "data.accessToken")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_TOKEN_TTL_SECONDS, "3600")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_REFRESH_AHEAD_SECONDS, "60")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_TOKEN_PREFIX, "Bearer ")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL, "http://auth.local/refresh")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_FIELD, "refreshToken")
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_JSON_PATH, "data.refreshToken")
                .doesNotContainKey("password");
        // 密码不 trim，原样进入 secretConfig（由凭证服务加密存储）
        assertThat(secCaptor.getValue()).containsExactly(Map.entry("password", " p@ss "));
    }

    @Test
    void createRejectsIncompleteOrInvalidFormLoginConfig() {
        when(sourceMapper.selectById("demo")).thenReturn(null);

        Map<String, String> noLoginUrl = validFormLoginPublic();
        noLoginUrl.remove(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL);
        assertInvalidFormLogin(noLoginUrl, Map.of("password", "pw"), "loginUrl 不能为空");

        Map<String, String> badScheme = validFormLoginPublic();
        badScheme.put(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL, "ftp://auth.local/login");
        assertInvalidFormLogin(badScheme, Map.of("password", "pw"), "http(s) URL");

        Map<String, String> noUsername = validFormLoginPublic();
        noUsername.remove(FormLoginTokenAuthStrategy.CONFIG_USERNAME);
        assertInvalidFormLogin(noUsername, Map.of("password", "pw"), "username 不能为空");

        Map<String, String> noTokenPath = validFormLoginPublic();
        noTokenPath.remove(FormLoginTokenAuthStrategy.CONFIG_TOKEN_JSON_PATH);
        assertInvalidFormLogin(noTokenPath, Map.of("password", "pw"), "tokenJsonPath 不能为空");

        Map<String, String> noRefreshPath = validFormLoginPublic();
        noRefreshPath.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL, "http://auth.local/refresh");
        assertInvalidFormLogin(noRefreshPath, Map.of("password", "pw"), "refreshTokenJsonPath");

        Map<String, String> badTtl = validFormLoginPublic();
        badTtl.put(FormLoginTokenAuthStrategy.CONFIG_TOKEN_TTL_SECONDS, "0");
        assertInvalidFormLogin(badTtl, Map.of("password", "pw"), "tokenTtlSeconds");

        Map<String, String> badAhead = validFormLoginPublic();
        badAhead.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_AHEAD_SECONDS, "3600");
        assertInvalidFormLogin(badAhead, Map.of("password", "pw"), "refreshAheadSeconds");

        Map<String, String> badContentType = validFormLoginPublic();
        badContentType.put(FormLoginTokenAuthStrategy.CONFIG_CONTENT_TYPE, "text/plain");
        assertInvalidFormLogin(badContentType, Map.of("password", "pw"), "contentType");

        assertInvalidFormLogin(validFormLoginPublic(), Map.of(), "password 不能为空");
        assertInvalidFormLogin(validFormLoginPublic(), null, "password 不能为空");

        verify(sourceMapper, never()).insert(any(ToolSource.class));
        verify(connectionService, never()).saveCredential(any(), any(), any(), any(), any());
    }

    private void assertInvalidFormLogin(Map<String, String> publicConfig, Map<String, String> secretConfig,
                                        String expectedMessage) {
        assertThatThrownBy(() -> service().create(
                formLoginCreateCommand(formLoginCredential(publicConfig, secretConfig))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(expectedMessage);
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateSameFormLoginStrategyKeepsStoredPasswordWhenOmitted() {
        ToolSource existing = row("booking", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("booking")).thenReturn(existing);
        Map<String, String> oldPublic = validFormLoginPublic();
        when(connectionService.inspectCredential("booking", SourceConnectionService.PURPOSE_INVOKE))
                .thenReturn(SourceConnectionService.CredentialInspection.ok(
                        new SourceConnectionService.CredentialSummary(
                                FormLoginTokenAuthStrategy.TYPE, oldPublic, true)));
        Map<String, String> newPublic = validFormLoginPublic();
        newPublic.put(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL, "http://auth2.local/login");

        service().update("booking", new SourceRegistryService.SourceCommand(
                "booking", "http://booking.local/openapi.json", null, true,
                null, null, null,
                formLoginCredential(newPublic, null), null, null, null, null, null, null));

        ArgumentCaptor<Map<String, String>> pubCaptor = ArgumentCaptor.forClass(Map.class);
        verify(connectionService).saveCredential(
                eq("booking"), eq(SourceConnectionService.PURPOSE_INVOKE),
                eq(FormLoginTokenAuthStrategy.TYPE), pubCaptor.capture(), isNull());
        assertThat(pubCaptor.getValue())
                .containsEntry(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL, "http://auth2.local/login");
    }

    @Test
    void updateSwitchingStrategyRequiresNewSecretInsteadOfReusingOtherStrategySecret() {
        ToolSource existing = row("booking", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("booking")).thenReturn(existing);
        when(connectionService.inspectCredential("booking", SourceConnectionService.PURPOSE_INVOKE))
                .thenReturn(SourceConnectionService.CredentialInspection.ok(
                        new SourceConnectionService.CredentialSummary(
                                "static-header", Map.of("headerName", "X-Service-Key"), true)));

        assertThatThrownBy(() -> service().update("booking", new SourceRegistryService.SourceCommand(
                "booking", "http://booking.local/openapi.json", null, true,
                null, null, null,
                formLoginCredential(validFormLoginPublic(), null), null, null, null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("password 不能为空");
        verify(connectionService, never()).saveCredential(
                eq("booking"), eq(SourceConnectionService.PURPOSE_INVOKE), any(), any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateCanOverwriteCredentialWhenStoredSummaryIsCorrupted() {
        ToolSource existing = row("booking", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("booking")).thenReturn(existing);
        when(connectionService.inspectCredential("booking", SourceConnectionService.PURPOSE_INVOKE))
                .thenReturn(SourceConnectionService.CredentialInspection.corrupted());

        service().update("booking", new SourceRegistryService.SourceCommand(
                "booking", "http://booking.local/openapi.json", null, true,
                null, null, null,
                formLoginCredential(validFormLoginPublic(), Map.of("password", "new-pw")), null, null, null, null, null, null));

        ArgumentCaptor<Map<String, String>> pubCaptor = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Map<String, String>> secCaptor = ArgumentCaptor.forClass(Map.class);
        verify(connectionService).saveCredential(
                eq("booking"), eq(SourceConnectionService.PURPOSE_INVOKE),
                eq(FormLoginTokenAuthStrategy.TYPE), pubCaptor.capture(), secCaptor.capture());
        assertThat(secCaptor.getValue()).containsEntry("password", "new-pw");
    }

    @Test
    void purgeDelegatesToPurgeService() {
        when(purgeService.purge("expense")).thenReturn(true);
        assertThat(service().purge("expense")).isTrue();
        verify(purgeService).purge("expense");
    }

    @Test
    void retiringSourcePublishesCredentialInvalidationEvent() {
        ToolSource existing = row("expense", ToolSource.ORIGIN_ADMIN);
        when(sourceMapper.selectById("expense")).thenReturn(existing);
        when(registryService.retireSource("gw1", "expense")).thenReturn(2);

        assertThat(service().retire("expense")).isTrue();

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, atLeastOnce()).publishEvent(captor.capture());
        assertThat(captor.getAllValues())
                .anySatisfy(event -> {
                    assertThat(event).isInstanceOf(SourceCredentialChangedEvent.class);
                    SourceCredentialChangedEvent changed = (SourceCredentialChangedEvent) event;
                    assertThat(changed.sourceKey()).isEqualTo("expense");
                    assertThat(changed.version()).isZero();
                });
    }
}
