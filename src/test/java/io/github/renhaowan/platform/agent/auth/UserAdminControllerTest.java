package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.ResponseEntity;

class UserAdminControllerTest {

    private final AppUserAdminService service = mock(AppUserAdminService.class);
    private final UserAdminController controller = new UserAdminController(service);

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    private static AppUserAdminService.UserView view(long id, Set<String> platformRoles,
                                                     Set<String> businessRoles, boolean enabled) {
        return new AppUserAdminService.UserView(id, "user" + id,
                platformRoles, platformRoles, businessRoles, businessRoles,
                enabled, LocalDateTime.now());
    }

    @Test
    void listPassesPageAndBothRoleFiltersAndCreateDelegatesBothRoleDomains() {
        AppUserAdminService.UserView v = view(3L, Set.of("ADMIN"), Set.of("STAFF", "reviewer"), true);
        PageQuery page = PageQuery.of(2, 20);
        when(service.page(page, "new", "ADMIN", "STAFF", true))
                .thenReturn(PageResult.of(List.of(v), 21, page));
        when(service.create(any())).thenReturn(v);

        ApiResponse<PageResult<AppUserAdminService.UserView>> listed =
                controller.list(2, 20, "new", "ADMIN", "STAFF", true);
        assertThat(listed.data().items()).containsExactly(v);
        verify(service).page(page, "new", "ADMIN", "STAFF", true);

        assertThat(controller.create(new UserAdminController.CreateUserRequest(
                "newbie", "password123", Set.of("ADMIN"), Set.of("STAFF", "reviewer"))).data()).isEqualTo(v);
        verify(service).create(new AppUserAdminService.CreateCommand(
                "newbie", "password123", Set.of("ADMIN"), Set.of("STAFF", "reviewer")));
    }

    @Test
    void roleOptionsAreExposedForUserManagement() {
        AppUserAdminService.RoleOptions options = new AppUserAdminService.RoleOptions(
                List.of(new AppUserAdminService.RoleOption("ADMIN", "管理员")),
                List.of(new AppUserAdminService.RoleOption("STAFF", "员工")));
        when(service.roleOptions()).thenReturn(options);

        assertThat(controller.roleOptions().data()).isEqualTo(options);
    }

    @Test
    void listIsReadableByUserAndIdentityAdminsWhileMutationsStayUserAdminOnly() throws Exception {
        Method list = UserAdminController.class.getMethod(
                "list", Integer.class, Integer.class, String.class, String.class, String.class, Boolean.class);
        RequiresPermission onList = AnnotatedElementUtils.findMergedAnnotation(list, RequiresPermission.class);
        assertThat(onList).isNotNull();
        assertThat(onList.value()).contains("admin:users", "admin:identities");
        assertThat(PlatformPermission.codes()).contains("admin:users", "admin:identities");

        Method create = UserAdminController.class.getMethod(
                "create", UserAdminController.CreateUserRequest.class);
        assertThat(AnnotatedElementUtils.findMergedAnnotation(create, RequiresPermission.class)).isNull();
        RequiresPermission onClass = AnnotatedElementUtils.findMergedAnnotation(
                UserAdminController.class, RequiresPermission.class);
        assertThat(onClass).isNotNull();
        assertThat(onClass.value()).containsExactly("admin:users");
    }

    @Test
    void mutationsUseCurrentUserAsActorAnd404WhenMissing() {
        UserContext.set(UserPrincipal.platformOnly(1L, "admin", Set.of("ADMIN"), Set.of("*")));
        AppUserAdminService.UserView v = view(2L, Set.of(), Set.of("STAFF"), false);
        when(service.setEnabled(2L, false, 1L)).thenReturn(Optional.of(v));
        when(service.setRoles(2L, Set.of("OPS"), Set.of("reviewer"), 1L)).thenReturn(Optional.empty());

        ResponseEntity<ApiResponse<AppUserAdminService.UserView>> enabled = controller.setEnabled(2L, false);
        assertThat(enabled.getStatusCode().value()).isEqualTo(200);
        assertThat(enabled.getBody().data().enabled()).isFalse();

        ResponseEntity<ApiResponse<AppUserAdminService.UserView>> missing = controller.setRoles(
                2L, new UserAdminController.RolesRequest(Set.of("OPS"), Set.of("reviewer")));
        assertThat(missing.getStatusCode().value()).isEqualTo(404);
        verify(service).setRoles(eq(2L), eq(Set.of("OPS")), eq(Set.of("reviewer")), eq(1L));
    }

    @Test
    void deleteUsesCurrentUserAsActorAnd404WhenMissing() {
        UserContext.set(UserPrincipal.platformOnly(1L, "admin", Set.of("ADMIN"), Set.of("*")));
        when(service.delete(2L, 1L)).thenReturn(true);
        when(service.delete(9L, 1L)).thenReturn(false);

        ResponseEntity<ApiResponse<Void>> ok = controller.delete(2L);
        assertThat(ok.getStatusCode().value()).isEqualTo(200);
        ResponseEntity<ApiResponse<Void>> missing = controller.delete(9L);
        assertThat(missing.getStatusCode().value()).isEqualTo(404);
        verify(service).delete(2L, 1L);
        verify(service).delete(9L, 1L);
    }

    @Test
    void resetPasswordUsesCurrentUserAsActorAnd404WhenMissing() {
        UserContext.set(UserPrincipal.platformOnly(1L, "admin", Set.of("ADMIN"), Set.of("*")));
        AppUserAdminService.UserView v = view(2L, Set.of(), Set.of("STAFF"), true);
        when(service.resetPassword(2L, "newpass123", 1L)).thenReturn(Optional.of(v));
        when(service.resetPassword(9L, "newpass123", 1L)).thenReturn(Optional.empty());

        ResponseEntity<ApiResponse<AppUserAdminService.UserView>> ok = controller.resetPassword(
                2L, new UserAdminController.PasswordResetRequest("newpass123"));
        assertThat(ok.getStatusCode().value()).isEqualTo(200);
        assertThat(ok.getBody().data()).isEqualTo(v);

        ResponseEntity<ApiResponse<AppUserAdminService.UserView>> missing = controller.resetPassword(
                9L, new UserAdminController.PasswordResetRequest("newpass123"));
        assertThat(missing.getStatusCode().value()).isEqualTo(404);
        verify(service).resetPassword(eq(2L), eq("newpass123"), eq(1L));
        verify(service).resetPassword(eq(9L), eq("newpass123"), eq(1L));
    }
}
