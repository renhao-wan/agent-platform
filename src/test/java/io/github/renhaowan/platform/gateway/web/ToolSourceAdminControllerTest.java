package io.github.renhaowan.platform.gateway.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.renhaowan.platform.agent.auth.PlatformPermission;
import io.github.renhaowan.platform.agent.auth.RequiresPermission;
import io.github.renhaowan.platform.common.GlobalExceptionHandler;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.registry.ContractSyncService;
import io.github.renhaowan.platform.gateway.registry.SourceConflictException;
import io.github.renhaowan.platform.gateway.registry.SourceRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 来源管理 HTTP 契约：400/404/409 的状态码与消息，以及凭证只入不出。 */
class ToolSourceAdminControllerTest {

    private final SourceRegistryService registry = mock(SourceRegistryService.class);
    private final ContractSyncService sync = mock(ContractSyncService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ToolSourceAdminController(registry, sync))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void sourceListIsReadableBySourceMappingAndToolAdminsWhileWritesStaySourceAdminOnly() throws Exception {
        Method list = ToolSourceAdminController.class.getMethod(
                "sources", Integer.class, Integer.class, String.class, String.class, Boolean.class, String.class);
        RequiresPermission onList = AnnotatedElementUtils.findMergedAnnotation(list, RequiresPermission.class);
        assertThat(onList).isNotNull();
        assertThat(onList.value()).contains("admin:sources", "admin:mappings", "admin:tools");
        assertThat(PlatformPermission.codes()).contains("admin:sources", "admin:mappings", "admin:tools");

        Method create = ToolSourceAdminController.class.getMethod(
                "create", ToolSourceAdminController.CreateSourceRequest.class);
        assertThat(AnnotatedElementUtils.findMergedAnnotation(create, RequiresPermission.class)).isNull();
        Method syncAll = ToolSourceAdminController.class.getMethod("syncAll");
        assertThat(AnnotatedElementUtils.findMergedAnnotation(syncAll, RequiresPermission.class)).isNull();
        RequiresPermission onClass = AnnotatedElementUtils.findMergedAnnotation(
                ToolSourceAdminController.class, RequiresPermission.class);
        assertThat(onClass).isNotNull();
        assertThat(onClass.value()).containsExactly("admin:sources");
    }

    @Test
    void createRejectsBlankContractUrl() throws Exception {
        mvc.perform(post("/admin/sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceKey\":\"demo\",\"contractUrl\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verify(registry, never()).create(any());
    }

    @Test
    void createRejectsSourceKeyWithIllegalCharacters() throws Exception {
        mvc.perform(post("/admin/sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceKey\":\"demo/../../etc\",\"contractUrl\":\"http://h/v3/api-docs\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verify(registry, never()).create(any());
    }

    @Test
    void duplicateCreateReturns409() throws Exception {
        when(registry.create(any())).thenThrow(new SourceConflictException("来源已存在：demo"));

        mvc.perform(post("/admin/sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceKey\":\"demo\",\"contractUrl\":\"http://h/v3/api-docs\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message").value("来源已存在：demo"));
    }

    @Test
    void createSynchronizesImmediatelyAndReturnsView() throws Exception {
        when(registry.create(any())).thenReturn(source("demo"));
        when(sync.sources()).thenReturn(List.of(view("demo")));

        mvc.perform(post("/admin/sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceKey\":\"demo\",\"contractUrl\":\"http://h/v3/api-docs\","
                                + "\"identityMode\":\"delegation-header\","
                                + "\"invokeCredential\":{\"strategyType\":\"static-header\","
                                + "\"publicConfig\":{\"headerName\":\"X-Service-Key\"},"
                                + "\"secretConfig\":{\"headerValue\":\"secret\"}}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceKey").value("demo"))
                .andExpect(jsonPath("$.data.invokeCredentialConfigured").value(true));

        verify(sync).syncByKey("demo");
    }

    @Test
    void createPassesIdentityModeAndCredentialToRegistry() throws Exception {
        when(registry.create(any())).thenReturn(source("demo"));
        when(sync.sources()).thenReturn(List.of(view("demo")));

        mvc.perform(post("/admin/sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceKey\":\"demo\",\"contractUrl\":\"http://h/v3/api-docs\","
                                + "\"identityMode\":\"shared-service-account\","
                                + "\"contractFetchMode\":\"dedicated\","
                                + "\"invokeCredential\":{\"strategyType\":\"static-header\","
                                + "\"publicConfig\":{\"headerName\":\"X-Service-Key\"},"
                                + "\"secretConfig\":{\"headerValue\":\"secret\"}},"
                                + "\"contractFetchCredential\":{\"strategyType\":\"static-header\","
                                + "\"publicConfig\":{\"headerName\":\"X-Fetch-Key\"},"
                                + "\"secretConfig\":{\"headerValue\":\"fetch-secret\"}}}"))
                .andExpect(status().isOk());

        ArgumentCaptor<SourceRegistryService.SourceCommand> captor =
                ArgumentCaptor.forClass(SourceRegistryService.SourceCommand.class);
        verify(registry).create(captor.capture());
        SourceRegistryService.SourceCommand command = captor.getValue();
        assertThat(command.identityMode()).isEqualTo("shared-service-account");
        assertThat(command.contractFetchMode()).isEqualTo("dedicated");
        assertThat(command.invokeCredential().strategyType()).isEqualTo("static-header");
        assertThat(command.invokeCredential().publicConfig()).containsEntry("headerName", "X-Service-Key");
        assertThat(command.invokeCredential().secretConfig()).containsEntry("headerValue", "secret");
        assertThat(command.contractFetchCredential().secretConfig()).containsEntry("headerValue", "fetch-secret");
    }

    @Test
    void createPassesPerUserTokenConfigToRegistry() throws Exception {
        when(registry.create(any())).thenReturn(source("iot"));
        when(sync.sources()).thenReturn(List.of(view("iot")));

        mvc.perform(post("/admin/sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceKey\":\"iot\",\"contractUrl\":\"http://h/v3/api-docs\","
                                + "\"identityMode\":\"per-user-token\","
                                + "\"userTokenHeaderName\":\"X-Token\","
                                + "\"userTokenPrefix\":\"\","
                                + "\"userTokenVerifyUrl\":\"http://h/api/me\","
                                + "\"userTokenUsernameJsonPath\":\"data.username\","
                                + "\"oauthClient\":{\"authorizeUrl\":\"https://iot.local/oauth/authorize\","
                                + "\"tokenUrl\":\"https://iot.local/oauth/token\","
                                + "\"clientId\":\"iot-client\",\"clientSecret\":\"client-secret\","
                                + "\"scope\":\"openid\"}}"))
                .andExpect(status().isOk());

        ArgumentCaptor<SourceRegistryService.SourceCommand> captor =
                ArgumentCaptor.forClass(SourceRegistryService.SourceCommand.class);
        verify(registry).create(captor.capture());
        SourceRegistryService.SourceCommand command = captor.getValue();
        assertThat(command.identityMode()).isEqualTo("per-user-token");
        assertThat(command.invokeCredential()).isNull();
        assertThat(command.userTokenHeaderName()).isEqualTo("X-Token");
        assertThat(command.userTokenPrefix()).isEmpty();
        assertThat(command.userTokenVerifyUrl()).isEqualTo("http://h/api/me");
        assertThat(command.userTokenUsernameJsonPath()).isEqualTo("data.username");
        assertThat(command.oauthClient()).isNotNull();
        assertThat(command.oauthClient().authorizeUrl()).isEqualTo("https://iot.local/oauth/authorize");
        assertThat(command.oauthClient().tokenUrl()).isEqualTo("https://iot.local/oauth/token");
        assertThat(command.oauthClient().clientId()).isEqualTo("iot-client");
        assertThat(command.oauthClient().clientSecret()).isEqualTo("client-secret");
        assertThat(command.oauthClient().scope()).isEqualTo("openid");
    }

    @Test
    void missingIdentityModeOrCredentialStrategyBecomesBadRequest() throws Exception {
        when(registry.create(any())).thenThrow(
                new IllegalArgumentException("新建来源必须显式选择用户身份模式"));

        mvc.perform(post("/admin/sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceKey\":\"demo\",\"contractUrl\":\"http://h/v3/api-docs\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("身份模式")));
    }

    @Test
    void updateMissingSourceReturns404() throws Exception {
        when(registry.update(anyString(), any())).thenReturn(Optional.empty());

        mvc.perform(put("/admin/sources/missing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"contractUrl\":\"http://h/v3/api-docs\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    void retireConfiguredSourceReturns409() throws Exception {
        when(registry.retire("booking")).thenThrow(
                new SourceConflictException("来源 booking 由配置文件管理，请在 platform.gateway.sources 中移除"));

        mvc.perform(delete("/admin/sources/booking"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("platform.gateway.sources")));
    }

    @Test
    void retireMissingSourceReturns404() throws Exception {
        when(registry.retire("missing")).thenReturn(false);

        mvc.perform(delete("/admin/sources/missing"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    void purgeRequiresRetiredAdminSourceAnd404WhenMissing() throws Exception {
        when(registry.purge("missing")).thenReturn(false);
        when(registry.purge("active")).thenThrow(new SourceConflictException("请先下线来源，再彻底删除"));
        when(registry.purge("expense")).thenReturn(true);

        mvc.perform(delete("/admin/sources/missing/permanent"))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/admin/sources/active/permanent"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("先下线")));
        mvc.perform(delete("/admin/sources/expense/permanent"))
                .andExpect(status().isOk());
    }

    @Test
    void syncMissingOrRetiredSourceReturns404() throws Exception {
        when(sync.syncByKey("gone")).thenReturn(Optional.empty());

        mvc.perform(post("/admin/sources/gone/sync"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    void listDisclosesPresenceButNeverTheCredentialValue() throws Exception {
        ToolSource iot = source("iot");
        iot.setGatewayId("gw1");
        SourceConnection connection = SourceConnection.defaultFor("iot");
        connection.setIdentityMode(SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        ContractSyncService.SourceView oauthView = ContractSyncService.SourceView.of(iot, connection,
                null, null,
                SourceConnectionService.CredentialInspection.ok(new SourceConnectionService.CredentialSummary(
                        "oauth2-code",
                        Map.of("authorizeUrl", "https://iot.local/authorize",
                                "tokenUrl", "https://iot.local/token",
                                "clientId", "iot-client"), true)));
        PageQuery page = PageQuery.of(1, 10);
        when(sync.pageSources(page, null, null, null, null))
                .thenReturn(PageResult.of(List.of(view("booking"), oauthView), 2, page));

        mvc.perform(get("/admin/sources"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].invokeCredentialConfigured").value(true))
                .andExpect(jsonPath("$.data.items[0].invokePublicConfig.headerName").value("X-Service-Key"))
                .andExpect(jsonPath("$.data.items[0].invokeSecretCiphertext").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].secretConfig").doesNotExist())
                .andExpect(jsonPath("$.data.items[1].userTokenOAuth.configured").value(true))
                .andExpect(jsonPath("$.data.items[1].userTokenOAuth.clientId").value("iot-client"))
                .andExpect(jsonPath("$.data.items[1].userTokenOAuth.clientSecretConfigured").value(true))
                .andExpect(jsonPath("$.data.items[1].userTokenOAuth.clientSecret").doesNotExist())
                .andExpect(jsonPath("$.data.total").value(2));
    }

    @Test
    void listPassesPagingAndFiltersToSyncService() throws Exception {
        PageQuery page = PageQuery.of(2, 20);
        when(sync.pageSources(page, "book", "OK", true, "shared-service-account"))
                .thenReturn(PageResult.of(List.of(view("booking")), 21, page));

        mvc.perform(get("/admin/sources")
                        .param("page", "2").param("size", "20")
                        .param("keyword", "book").param("status", "OK").param("enabled", "true")
                        .param("identityMode", "shared-service-account"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(21))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.size").value(20));
    }

    private static ToolSource source(String key) {
        ToolSource source = new ToolSource();
        source.setSourceKey(key);
        source.setGatewayId("gw1");
        source.setContractUrl("http://h/v3/api-docs");
        source.setEnabled(1);
        source.setStatus(ToolSource.STATUS_OK);
        return source;
    }

    private static ContractSyncService.SourceView view(String key) {
        return ContractSyncService.SourceView.of(source(key), SourceConnection.defaultFor(key),
                SourceConnectionService.CredentialInspection.ok(new SourceConnectionService.CredentialSummary(
                        "static-header", Map.of("headerName", "X-Service-Key"), true)),
                null);
    }
}
