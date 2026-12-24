package io.github.renhaowan.platform.agent.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.tool.ToolGateway;
import io.github.renhaowan.platform.agent.tool.builtin.impl.GetMyCapabilitiesTool;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class GetMyCapabilitiesToolTest {

    @Mock
    private RbacService rbacService;
    @Mock
    private ToolGateway toolGateway;

    private final UserPrincipal staff = new UserPrincipal(7L, "staff01",
            Set.of(), Set.of("STAFF"), Set.of(), Set.of("booking:search"), "feishu");

    @Test
    void returnsPlatformAndBusinessPermissionsSeparatelyAndToolAccessibility() {
        when(rbacService.listPlatformRoles()).thenReturn(List.of(
                new RbacService.RoleView("ADMIN", "管理员", "", true, Set.of(), 1)));
        when(rbacService.listBusinessRoles()).thenReturn(List.of(
                new RbacService.RoleView("STAFF", "普通员工", "", true, Set.of(), 1)));
        when(rbacService.platformPermissionCatalog()).thenReturn(new RbacService.PermissionCatalogView(List.of(
                new RbacService.PermissionGroup("platform", "平台管理", null, List.of(
                        new RbacService.PermissionItem("admin:users", "用户管理", "管理平台用户",
                                "platform", 0, false))))));
        when(rbacService.businessPermissionCatalog()).thenReturn(new RbacService.PermissionCatalogView(List.of(
                new RbacService.PermissionGroup("source:booking", "业务系统 · booking", "booking", List.of(
                        new RbacService.PermissionItem("booking:search", null, null, "contract", 1, false),
                        new RbacService.PermissionItem("booking:cancel", null, null, "contract", 1, false))))));
        when(toolGateway.listTools()).thenReturn(List.of(
                tool("searchAvailable", "查询可用会议室", "booking:search"),
                tool("listRooms", "列出会议室", null),
                tool("cancelBooking", "取消预订", "booking:cancel")));

        BuiltinToolResult result = new GetMyCapabilitiesTool(rbacService, toolGateway)
                .execute(new BuiltinToolContext("s1", staff), "{}");

        assertThat(result.isError()).isFalse();
        assertThat(result.text())
                .contains("staff01", "平台角色：无", "业务角色：普通员工（STAFF）")
                .contains("平台管理权限：无")
                .contains("业务工具权限：", "业务系统 · booking：booking:search")
                .contains("可直接调用的业务工具（2 个）", "searchAvailable", "listRooms")
                .contains("需要额外权限的业务工具（1 个）", "cancelBooking", "需要 booking:cancel")
                .doesNotContain("admin:users", "用户管理");
    }

    private static ToolDefinition tool(String name, String description, String permission) {
        ToolDefinition tool = new ToolDefinition();
        tool.setName(name);
        tool.setDescription(description);
        tool.setContractRequiredPermission(permission);
        return tool;
    }
}
