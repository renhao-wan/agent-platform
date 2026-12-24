package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.common.ApiResponse;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class BusinessRoleAdminControllerTest {

    private final RbacService rbacService = mock(RbacService.class);
    private final BusinessRoleAdminController controller = new BusinessRoleAdminController(rbacService);

    @Test
    void businessRolesAndCatalogAreServed() {
        RbacService.RoleView view = new RbacService.RoleView(
                "STAFF", "员工", "业务角色", true, Set.of("booking:cancel"), 2);
        when(rbacService.listBusinessRoles()).thenReturn(List.of(view));
        RbacService.PermissionCatalogView catalog = new RbacService.PermissionCatalogView(List.of());
        when(rbacService.businessPermissionCatalog()).thenReturn(catalog);

        assertThat(controller.roles().data()).containsExactly(view);
        assertThat(controller.permissions().data()).isEqualTo(catalog);
    }

    @Test
    void businessPermissionsAreReplacedForTheGivenRole() {
        ResponseEntity<ApiResponse<Void>> response = controller.updatePermissions(
                "STAFF", new BusinessRoleAdminController.PermissionsBody(Set.of("booking:cancel")));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(rbacService).replaceBusinessPermissions("STAFF", Set.of("booking:cancel"));
    }

    @Test
    void invalidPermissionCodeYields400AndUnknownRoleYields404() {
        doThrow(new IllegalArgumentException("权限码格式不合法：Bad"))
                .when(rbacService).replaceBusinessPermissions("STAFF", Set.of("Bad"));
        doThrow(new IllegalArgumentException("角色不存在：GHOST"))
                .when(rbacService).replaceBusinessPermissions("GHOST", Set.of("booking:list"));

        assertThat(controller.updatePermissions("STAFF",
                new BusinessRoleAdminController.PermissionsBody(Set.of("Bad")))
                .getStatusCode().value()).isEqualTo(400);
        assertThat(controller.updatePermissions("GHOST",
                new BusinessRoleAdminController.PermissionsBody(Set.of("booking:list")))
                .getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void roleCrudDelegates() {
        RbacService.RoleView view = new RbacService.RoleView(
                "reviewer", "报销审核员", "业务角色", false, Set.of(), 0);
        when(rbacService.createBusinessRole(new RbacService.RoleCommand("reviewer", "报销审核员", "业务角色")))
                .thenReturn(view);
        when(rbacService.updateBusinessRole("reviewer", new RbacService.RoleUpdateCommand("审核员2", "")))
                .thenReturn(view);

        assertThat(controller.createRole(new BusinessRoleAdminController.RoleCreateRequest(
                "reviewer", "报销审核员", "业务角色")).getBody().data().code()).isEqualTo("reviewer");
        assertThat(controller.updateRole("reviewer",
                new BusinessRoleAdminController.RoleUpdateRequest("审核员2", ""))
                .getStatusCode().value()).isEqualTo(200);
        assertThat(controller.deleteRole("reviewer").getStatusCode().value()).isEqualTo(200);
        verify(rbacService).deleteBusinessRole("reviewer");
    }
}
