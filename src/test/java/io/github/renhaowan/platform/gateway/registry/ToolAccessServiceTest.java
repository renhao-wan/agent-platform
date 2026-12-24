package io.github.renhaowan.platform.gateway.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.GenericHttpForwarder;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentity;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityStrategyRegistry;
import io.github.renhaowan.platform.gateway.forward.identity.impl.DelegationHeaderIdentityStrategy;
import io.github.renhaowan.platform.gateway.forward.identity.impl.PerUserTokenIdentityStrategy;
import io.github.renhaowan.platform.gateway.forward.identity.impl.SharedServiceAccountIdentityStrategy;
import io.github.renhaowan.platform.gateway.mapping.UserMappingService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 清单组装、执行点鉴权与出站映射的契约测试——闸门 2 是平台的安全边界，断言必须直白可见。 */
@ExtendWith(MockitoExtension.class)
class ToolAccessServiceTest {

    private static final String GATEWAY = "gw1";
    private static final String SOURCE = "booking";

    @Mock
    private ToolRegistryService registryService;

    @Mock
    private GenericHttpForwarder forwarder;

    @Mock
    private UserMappingService userMappingService;

    @Mock
    private SourceConnectionService connectionService;

    private ToolAccessService service() {
        OutboundIdentityStrategyRegistry identityStrategies = new OutboundIdentityStrategyRegistry(List.of(
                new DelegationHeaderIdentityStrategy(userMappingService),
                new SharedServiceAccountIdentityStrategy(),
                new PerUserTokenIdentityStrategy()));
        return new ToolAccessService(registryService, forwarder, connectionService, identityStrategies);
    }

    private void givenConnection(String sourceKey, String identityMode) {
        SourceConnection connection = new SourceConnection();
        connection.setSourceKey(sourceKey);
        connection.setIdentityMode(identityMode);
        connection.setOnBehalfHeaderName(SourceConnectionService.DEFAULT_ON_BEHALF_HEADER);
        when(connectionService.findConnection(sourceKey)).thenReturn(Optional.of(connection));
    }

    private void givenDelegation() {
        givenConnection(SOURCE, SourceConnectionService.IDENTITY_DELEGATION_HEADER);
    }

    private ToolDefinition tool(String name, String requiredPermission) {
        ToolDefinition tool = new ToolDefinition();
        tool.setName(name);
        tool.setSourceKey(SOURCE);
        tool.setDescription("desc " + name);
        tool.setContractRequiredPermission(requiredPermission);
        return tool;
    }

    private UserPrincipal user(long uid, String... permissions) {
        return UserPrincipal.businessOnly(uid, "STAFF", Set.of(), Set.of(permissions));
    }

    private void givenEnabled(ToolDefinition... tools) {
        when(registryService.listEnabled(GATEWAY)).thenReturn(List.of(tools));
    }

    private void givenMapping(long uid, String externalUserId) {
        when(userMappingService.findExternalUserId(SOURCE, uid)).thenReturn(Optional.of(externalUserId));
    }

    private void givenForwardSuccess(String body) {
        when(forwarder.forward(any(ToolDefinition.class), any(), any(OutboundIdentity.class)))
                .thenReturn(new GenericHttpForwarder.ForwardResult(true, 200, body, null));
    }

    private OutboundIdentity captureForwardedIdentity() {
        ArgumentCaptor<OutboundIdentity> captor = ArgumentCaptor.forClass(OutboundIdentity.class);
        verify(forwarder).forward(any(ToolDefinition.class), any(), captor.capture());
        return captor.getValue();
    }

    // ---------- 闸门 1：清单组装（不做权限裁剪） ----------

    @Test
    void modelSeesEveryEnabledToolRegardlessOfPermission() {
        givenEnabled(tool("search_rooms", null), tool("cancel_booking", "booking:cancel"));

        // 无权工具也下发——在这里裁掉，模型只会答"我没有这个功能"，把权限问题说成能力问题
        assertThat(service().listForModel(GATEWAY))
                .extracting(ToolDefinition::getName)
                .containsExactly("search_rooms", "cancel_booking");
    }

    @Test
    void permissionRequirementTravelsWithTheToolSoDescriptionCanDiscloseIt() {
        givenEnabled(tool("search_rooms", null), tool("cancel_booking", "booking:cancel"));

        assertThat(service().listForModel(GATEWAY))
                .extracting(ToolDefinition::effectiveRequiredPermission)
                .containsExactly(null, "booking:cancel");
    }

    @Test
    void manualPermissionOverrideWinsOverContractDeclaration() {
        ToolDefinition tool = tool("cancel_booking", "booking:cancel");
        tool.setPermissionOverridden(1);
        tool.setRequiredPermission("iot:admin");
        when(registryService.find(GATEWAY, "cancel_booking")).thenReturn(Optional.of(tool));

        assertThat(service().invoke(GATEWAY, user(9L, "booking:cancel"), "cancel_booking", "{}").text())
                .contains("权限不足").contains("iot:admin");
        verify(forwarder, never()).forward(any(), any(), any());

        givenDelegation();
        givenMapping(9L, "emp-9");
        givenForwardSuccess("{}");
        assertThat(service().invoke(GATEWAY, user(9L, "iot:admin"), "cancel_booking", "{}").isError()).isFalse();
    }

    @Test
    void manualOpenPermissionOverridesContractRequirement() {
        ToolDefinition tool = tool("cancel_booking", "booking:cancel");
        tool.setPermissionOverridden(1);
        tool.setRequiredPermission(null);
        when(registryService.find(GATEWAY, "cancel_booking")).thenReturn(Optional.of(tool));
        givenDelegation();
        givenMapping(9L, "emp-9");
        givenForwardSuccess("{}");

        assertThat(service().invoke(GATEWAY, user(9L), "cancel_booking", "{}").isError()).isFalse();
    }

    @Test
    void missingRequiredParameterIsRejectedBeforeForwarding() {
        ToolDefinition tool = tool("create_booking", null);
        tool.setUrlTemplate("http://booking.local/api/bookings/{id}");
        tool.setInputSchema("{\"type\":\"object\",\"properties\":{\"roomId\":{\"type\":\"integer\"}},\"required\":[\"roomId\"]}");
        when(registryService.find(GATEWAY, "create_booking")).thenReturn(Optional.of(tool));

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(9L), "create_booking", "{}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("缺少必填参数").contains("roomId").contains("id");
        verify(forwarder, never()).forward(any(), any(), any());
    }

    @Test
    void corruptInputSchemaReturnsExplicitErrorInsteadOfForwarding() {
        ToolDefinition tool = tool("search_rooms", null);
        tool.setInputSchema("{not-json");
        when(registryService.find(GATEWAY, "search_rooms")).thenReturn(Optional.of(tool));

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(9L), "search_rooms", "{}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("参数定义无法解析");
        verify(forwarder, never()).forward(any(), any(), any());
    }

    // ---------- 闸门 2：执行点鉴权 ----------

    @Test
    void missingPermissionIsDeniedBeforeForwarding() {
        when(registryService.find(GATEWAY, "cancel_booking"))
                .thenReturn(Optional.of(tool("cancel_booking", "booking:cancel")));

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(9L), "cancel_booking", "{\"id\":13}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("权限不足").contains("booking:cancel");
        verify(forwarder, never()).forward(any(), any(), any());
        verify(userMappingService, never()).findExternalUserId(any(), any());
    }

    @Test
    void matchingPermissionIsForwarded() {
        when(registryService.find(GATEWAY, "cancel_booking"))
                .thenReturn(Optional.of(tool("cancel_booking", "booking:cancel")));
        givenDelegation();
        givenMapping(9L, "emp-9");
        givenForwardSuccess("{\"status\":\"CANCELLED\"}");

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(9L, "booking:cancel"), "cancel_booking", "{\"id\":13}");

        assertThat(result.isError()).isFalse();
        assertThat(result.text()).contains("CANCELLED");
        OutboundIdentity identity = captureForwardedIdentity();
        assertThat(identity.mode()).isEqualTo(OutboundIdentityMode.DELEGATION_HEADER);
        assertThat(identity.onBehalfOfUserId()).isEqualTo("emp-9");
        assertThat(identity.platformUserId()).isEqualTo(9L);
    }

    @Test
    void wildcardPermissionCoversEveryRequiredPermission() {
        when(registryService.find(GATEWAY, "cancel_booking"))
                .thenReturn(Optional.of(tool("cancel_booking", "booking:cancel")));
        givenDelegation();
        givenMapping(9L, "emp-9");
        givenForwardSuccess("{}");

        assertThat(service().invoke(GATEWAY, user(9L, "*"), "cancel_booking", "{}").isError()).isFalse();
    }

    @Test
    void publicToolIsForwardedWithoutPermission() {
        when(registryService.find(GATEWAY, "search_rooms"))
                .thenReturn(Optional.of(tool("search_rooms", null)));
        givenDelegation();
        givenMapping(9L, "emp-9");
        givenForwardSuccess("{\"rooms\":3}");

        assertThat(service().invoke(GATEWAY, user(9L), "search_rooms", "{}").isError()).isFalse();
    }

    @Test
    void mappedExternalUserIdTravelsWithTheCallSoBackendCanOwnDataPerUser() {
        when(registryService.find(GATEWAY, "list_bookings"))
                .thenReturn(Optional.of(tool("list_bookings", null)));
        givenDelegation();
        givenMapping(42L, "ST-0042");
        givenForwardSuccess("[]");

        service().invoke(GATEWAY, user(42L), "list_bookings", "{}");

        // 身份必须是出站映射得到的业务系统用户号，而不是平台 uid（同 id 只是旧假设）
        OutboundIdentity identity = captureForwardedIdentity();
        assertThat(identity.onBehalfOfUserId()).isEqualTo("ST-0042");
        assertThat(identity.platformUserId()).isEqualTo(42L);
        assertThat(identity.mode()).isEqualTo(OutboundIdentityMode.DELEGATION_HEADER);
    }

    @Test
    void unmappedUserIsRejectedFailClosedWithoutForwarding() {
        when(registryService.find(GATEWAY, "list_bookings"))
                .thenReturn(Optional.of(tool("list_bookings", null)));
        givenDelegation();
        when(userMappingService.findExternalUserId(SOURCE, 42L)).thenReturn(Optional.empty());

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(42L), "list_bookings", "{}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("账号映射").contains("联系管理员");
        verify(forwarder, never()).forward(any(), any(), any());
    }

    @Test
    void mappingIsResolvedPerToolSource() {
        ToolDefinition expenseTool = tool("list_expenses", null);
        expenseTool.setSourceKey("expense");
        when(registryService.find(GATEWAY, "list_expenses")).thenReturn(Optional.of(expenseTool));
        givenConnection("expense", SourceConnectionService.IDENTITY_DELEGATION_HEADER);
        when(userMappingService.findExternalUserId("expense", 9L)).thenReturn(Optional.of("9001"));
        givenForwardSuccess("{}");

        assertThat(service().invoke(GATEWAY, user(9L), "list_expenses", "{}").isError()).isFalse();
        ArgumentCaptor<OutboundIdentity> captor = ArgumentCaptor.forClass(OutboundIdentity.class);
        verify(forwarder).forward(eq(expenseTool), any(), captor.capture());
        assertThat(captor.getValue().onBehalfOfUserId()).isEqualTo("9001");
        assertThat(captor.getValue().platformUserId()).isEqualTo(9L);
    }

    // ---------- 身份模式：共享服务账号不查映射、不附代表用户头 ----------

    @Test
    void sharedServiceAccountSkipsMappingAndDoesNotSendOnBehalfOfHeader() {
        when(registryService.find(GATEWAY, "list_bookings"))
                .thenReturn(Optional.of(tool("list_bookings", null)));
        givenConnection(SOURCE, SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT);
        givenForwardSuccess("[]");

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(42L), "list_bookings", "{}");

        assertThat(result.isError()).isFalse();
        verify(userMappingService, never()).findExternalUserId(any(), any());
        OutboundIdentity identity = captureForwardedIdentity();
        assertThat(identity.mode()).isEqualTo(OutboundIdentityMode.SHARED_SERVICE_ACCOUNT);
        assertThat(identity.onBehalfOfUserId()).isNull();
        assertThat(identity.platformUserId()).isEqualTo(42L);
    }

    @Test
    void perUserTokenModeForwardsWithoutMappingAndPassesPlatformUserId() {
        ToolDefinition tool = tool("list_bookings", null);
        when(registryService.find(GATEWAY, "list_bookings")).thenReturn(Optional.of(tool));
        givenConnection(SOURCE, SourceConnectionService.IDENTITY_PER_USER_TOKEN);
        givenForwardSuccess("[]");

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(42L), "list_bookings", "{}");

        assertThat(result.isError()).isFalse();
        verify(userMappingService, never()).findExternalUserId(any(), any());
        ArgumentCaptor<OutboundIdentity> captor = ArgumentCaptor.forClass(OutboundIdentity.class);
        verify(forwarder).forward(eq(tool), any(), captor.capture());
        assertThat(captor.getValue().mode()).isEqualTo(OutboundIdentityMode.PER_USER_TOKEN);
        assertThat(captor.getValue().onBehalfOfUserId()).isNull();
        assertThat(captor.getValue().platformUserId()).isEqualTo(42L);
    }

    @Test
    void unknownIdentityModeFailsClosedWithoutForwarding() {
        when(registryService.find(GATEWAY, "list_bookings"))
                .thenReturn(Optional.of(tool("list_bookings", null)));
        givenConnection(SOURCE, "unknown-mode");

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(42L), "list_bookings", "{}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("身份模式").contains("联系管理员");
        verify(forwarder, never()).forward(any(), any(), any());
    }

    @Test
    void missingConnectionConfigurationFailsClosed() {
        when(registryService.find(GATEWAY, "list_bookings"))
                .thenReturn(Optional.of(tool("list_bookings", null)));
        when(connectionService.findConnection(SOURCE)).thenReturn(Optional.empty());

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(42L), "list_bookings", "{}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("连接信息").contains("联系管理员");
        verify(forwarder, never()).forward(any(), any(), any());
    }

    // ---------- 弹确认前的只读预判（不能替代闸门 2） ----------

    @Test
    void precheckTellsTheLoopToSkipConfirmForMissingPermission() {
        when(registryService.find(GATEWAY, "cancel_booking"))
                .thenReturn(Optional.of(tool("cancel_booking", "booking:cancel")));

        Optional<String> denial = service().denial(GATEWAY, user(9L), "cancel_booking");

        assertThat(denial).isPresent();
        assertThat(denial.get()).contains("权限不足").contains("booking:cancel");
        verify(forwarder, never()).forward(any(), any(), any());
    }

    @Test
    void precheckPassesForMatchingPermissionAndUnknownToolsAreDenied() {
        when(registryService.find(GATEWAY, "cancel_booking"))
                .thenReturn(Optional.of(tool("cancel_booking", "booking:cancel")));
        when(registryService.find(GATEWAY, "ghost"))
                .thenReturn(Optional.empty());

        assertThat(service().denial(GATEWAY, user(9L, "booking:cancel"), "cancel_booking")).isEmpty();
        assertThat(service().denial(GATEWAY, user(9L, "booking:cancel"), "ghost")).hasValueSatisfying(
                reason -> assertThat(reason).contains("unknown tool"));
    }

    // ---------- 失败一律回喂文本，不抛异常 ----------

    @Test
    void unknownToolIsErrorResultNotException() {
        when(registryService.find(GATEWAY, "nope")).thenReturn(Optional.empty());

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(9L, "*"), "nope", "{}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("unknown tool");
        verify(forwarder, never()).forward(any(), any(), any());
    }

    @Test
    void backendFailureIsCarriedBackAsErrorText() {
        when(registryService.find(GATEWAY, "create_booking"))
                .thenReturn(Optional.of(tool("create_booking", null)));
        givenDelegation();
        givenMapping(9L, "emp-9");
        when(forwarder.forward(any(ToolDefinition.class), any(), any(OutboundIdentity.class)))
                .thenReturn(new GenericHttpForwarder.ForwardResult(
                        false, 500, "", "backend responded 500"));

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(9L), "create_booking", "{}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("500");
    }

    @Test
    void malformedArgumentsAreReportedWithoutForwarding() {
        when(registryService.find(GATEWAY, "search_rooms"))
                .thenReturn(Optional.of(tool("search_rooms", null)));

        ToolAccessService.ToolCallResult result =
                service().invoke(GATEWAY, user(9L), "search_rooms", "{not json");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("JSON");
        verify(forwarder, never()).forward(any(), any(), any());
    }

    @Test
    void blankArgumentsAreTreatedAsNoArguments() {
        when(registryService.find(GATEWAY, "list_rooms"))
                .thenReturn(Optional.of(tool("list_rooms", null)));
        givenDelegation();
        givenMapping(9L, "emp-9");
        givenForwardSuccess("[]");

        assertThat(service().invoke(GATEWAY, user(9L), "list_rooms", "").isError()).isFalse();
    }
}
