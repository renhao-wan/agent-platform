package io.github.renhaowan.platform.agent.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.tool.ToolGateway;
import io.github.renhaowan.platform.agent.tool.builtin.impl.ListMySystemsTool;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.mapping.UserMappingService;
import io.github.renhaowan.platform.gateway.registry.SourceRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ListMySystemsToolTest {

    @Mock
    private SourceRegistryService sourceRegistry;
    @Mock
    private SourceConnectionService connectionService;
    @Mock
    private UserMappingService userMappingService;
    @Mock
    private UserTokenService userTokenService;
    @Mock
    private ToolGateway toolGateway;

    private final UserPrincipal staff = UserPrincipal.businessOnly(7L, "staff01", Set.of(), Set.of("booking:search"));

    private ListMySystemsTool tool() {
        return new ListMySystemsTool(sourceRegistry, connectionService, userMappingService,
                userTokenService, toolGateway);
    }

    @Test
    void reportsAvailabilityByIdentityModeWithoutInternalDetails() {
        when(sourceRegistry.listActive()).thenReturn(List.of(
                source("booking"), source("expense"), source("repair")));
        SourceConnection booking = connection("booking",
                SourceConnectionService.IDENTITY_DELEGATION_HEADER);
        when(connectionService.findConnection("booking")).thenReturn(Optional.of(booking));
        when(connectionService.findConnection("expense")).thenReturn(Optional.of(
                connection("expense", SourceConnectionService.IDENTITY_PER_USER_TOKEN)));
        when(connectionService.findConnection("repair")).thenReturn(Optional.of(
                connection("repair", SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT)));
        when(userMappingService.findExternalUserId("booking", 7L)).thenReturn(Optional.of("B001"));
        when(userTokenService.tokenStatus("expense", 7L)).thenReturn(UserTokenService.TokenStatus.MISSING);
        when(toolGateway.listTools()).thenReturn(List.of(
                tool("searchAvailable", "booking", "booking:search"),
                tool("cancelBooking", "booking", "booking:cancel"),
                tool("submitExpense", "expense", null)));

        BuiltinToolResult result = tool().execute(new BuiltinToolContext("s1", staff), "{}");

        assertThat(result.isError()).isFalse();
        assertThat(result.text())
                .contains("booking：可直接使用（1/2 个工具可调用）")
                .contains("expense：尚未绑定个人令牌，请私聊发送 /bind expense 获取绑定链接（已接入 1 个工具）")
                .contains("repair：已接入，暂无启用工具")
                .doesNotContain("http://", "B001", "secret", "base-url");
    }

    @Test
    void reportsMissingMappingAndInvalidTokenWithActionableHints() {
        when(sourceRegistry.listActive()).thenReturn(List.of(source("booking"), source("expense")));
        when(connectionService.findConnection("booking")).thenReturn(Optional.of(
                connection("booking", SourceConnectionService.IDENTITY_DELEGATION_HEADER)));
        when(connectionService.findConnection("expense")).thenReturn(Optional.of(
                connection("expense", SourceConnectionService.IDENTITY_PER_USER_TOKEN)));
        when(userMappingService.findExternalUserId("booking", 7L)).thenReturn(Optional.empty());
        when(userTokenService.tokenStatus("expense", 7L)).thenReturn(UserTokenService.TokenStatus.INVALID);
        when(toolGateway.listTools()).thenReturn(List.of());

        BuiltinToolResult result = tool().execute(new BuiltinToolContext("s1", staff), "{}");

        assertThat(result.text())
                .contains("booking：未配置业务账号映射，请联系管理员开通")
                .contains("expense：个人令牌已失效，请私聊发送 /bind expense 重新绑定");
    }

    private static ToolSource source(String key) {
        ToolSource source = new ToolSource();
        source.setSourceKey(key);
        source.setBaseUrl("http://internal.example/" + key);
        source.setContractUrl("http://internal.example/" + key + "/v3/api-docs");
        return source;
    }

    private static SourceConnection connection(String key, String mode) {
        SourceConnection connection = SourceConnection.defaultFor(key);
        connection.setIdentityMode(mode);
        return connection;
    }

    private static ToolDefinition tool(String name, String sourceKey, String permission) {
        ToolDefinition tool = new ToolDefinition();
        tool.setName(name);
        tool.setSourceKey(sourceKey);
        tool.setContractRequiredPermission(permission);
        return tool;
    }
}
