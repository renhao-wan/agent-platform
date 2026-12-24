package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.maintenance.RetentionCleanupService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class RbacAdminControllerTest {

    private final RbacService rbacService = mock(RbacService.class);
    private final RbacAuditService auditService = mock(RbacAuditService.class);
    private final RetentionCleanupService retentionCleanupService = mock(RetentionCleanupService.class);
    private final RbacAdminController controller =
            new RbacAdminController(rbacService, auditService, retentionCleanupService);

    @Test
    void platformRolesAreServedWithPermissionsAndUserCount() {
        RbacService.RoleView view = new RbacService.RoleView(
                "OPS", "运维", "平台运维", true, Set.of("admin:tools"), 3);
        when(rbacService.listPlatformRoles()).thenReturn(List.of(view));

        ApiResponse<List<RbacService.RoleView>> response = controller.roles();

        assertThat(response.code()).isEqualTo(ApiResponse.OK_CODE);
        assertThat(response.data()).containsExactly(view);
    }

    @Test
    void platformPermissionCatalogIsExposed() {
        RbacService.PermissionCatalogView catalog = new RbacService.PermissionCatalogView(List.of());
        when(rbacService.platformPermissionCatalog()).thenReturn(catalog);

        assertThat(controller.permissions().data()).isEqualTo(catalog);
    }

    @Test
    void platformPermissionsAreReplacedForTheGivenRole() {
        ResponseEntity<ApiResponse<Void>> response = controller.updatePermissions(
                "OPS", new RbacAdminController.PermissionsBody(Set.of("admin:tools")));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(rbacService).replacePlatformPermissions("OPS", Set.of("admin:tools"));
    }

    @Test
    void invalidPermissionCodeYields400() {
        doThrow(new IllegalArgumentException("平台权限码未登记或不合法：Bad"))
                .when(rbacService).replacePlatformPermissions("OPS", Set.of("Bad"));

        ResponseEntity<ApiResponse<Void>> response = controller.updatePermissions(
                "OPS", new RbacAdminController.PermissionsBody(Set.of("Bad")));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().message()).contains("未登记或不合法");
    }

    @Test
    void unknownRoleYields404() {
        doThrow(new IllegalArgumentException("角色不存在：GHOST")).when(rbacService)
                .replacePlatformPermissions("GHOST", Set.of("admin:users"));

        ResponseEntity<ApiResponse<Void>> response = controller.updatePermissions(
                "GHOST", new RbacAdminController.PermissionsBody(Set.of("admin:users")));

        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody().message()).contains("角色不存在");
    }

    @Test
    void roleCrudDelegatesAndMapsErrors() {
        RbacService.RoleView view = new RbacService.RoleView(
                "reviewer", "审核员", "平台审核", false, Set.of(), 0);
        when(rbacService.createPlatformRole(new RbacService.RoleCommand("reviewer", "审核员", "平台审核")))
                .thenReturn(view);
        when(rbacService.updatePlatformRole("reviewer", new RbacService.RoleUpdateCommand("审核员2", "")))
                .thenReturn(view);

        ResponseEntity<ApiResponse<RbacService.RoleView>> created = controller.createRole(
                new RbacAdminController.RoleCreateRequest("reviewer", "审核员", "平台审核"));
        assertThat(created.getStatusCode().value()).isEqualTo(200);
        assertThat(created.getBody().data().code()).isEqualTo("reviewer");

        ResponseEntity<ApiResponse<RbacService.RoleView>> updated = controller.updateRole(
                "reviewer", new RbacAdminController.RoleUpdateRequest("审核员2", ""));
        assertThat(updated.getStatusCode().value()).isEqualTo(200);

        ResponseEntity<ApiResponse<Void>> deleted = controller.deleteRole("reviewer");
        assertThat(deleted.getStatusCode().value()).isEqualTo(200);
        verify(rbacService).deletePlatformRole("reviewer");

        doThrow(new IllegalArgumentException("内置角色不可删除：ADMIN"))
                .when(rbacService).deletePlatformRole("ADMIN");
        assertThat(controller.deleteRole("ADMIN").getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void auditIsServedAsPage() {
        PageQuery page = PageQuery.of(1, 20);
        RbacAuditService.AuditView view = new RbacAuditService.AuditView(
                1L, 1L, "admin", "platform-role.create", "platform-role", "reviewer",
                "新建平台角色", null, null);
        when(auditService.page(page)).thenReturn(PageResult.of(List.of(view), 1, page));

        ApiResponse<PageResult<RbacAuditService.AuditView>> response = controller.audit(1, 20);

        assertThat(response.data().items()).containsExactly(view);
    }

    @Test
    void auditRetentionAndPurgeDelegateToCleanupService() {
        when(retentionCleanupService.auditRetentionDays()).thenReturn(180);
        LocalDateTime cutoff = LocalDateTime.of(2025, 12, 3, 0, 0);
        when(retentionCleanupService.purgeExpiredAudit())
                .thenReturn(new RetentionCleanupService.AuditPurgeResult(4, cutoff));

        assertThat(controller.auditRetention().data().retentionDays()).isEqualTo(180);
        RetentionCleanupService.AuditPurgeResult result = controller.purgeAudit().data();
        assertThat(result.deleted()).isEqualTo(4);
        assertThat(result.cutoff()).isEqualTo(cutoff);
    }
}
