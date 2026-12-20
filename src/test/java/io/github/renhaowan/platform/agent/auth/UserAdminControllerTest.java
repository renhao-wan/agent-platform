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
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class UserAdminControllerTest {

    private final AppUserAdminService service = mock(AppUserAdminService.class);
    private final UserAdminController controller = new UserAdminController(service);

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    private static AppUserAdminService.UserView view(long id, String role, boolean enabled) {
        return new AppUserAdminService.UserView(id, "user" + id, role, role, enabled, LocalDateTime.now());
    }

    @Test
    void listPassesPageAndFiltersAndCreateDelegatesToService() {
        AppUserAdminService.UserView v = view(3L, "STAFF", true);
        PageQuery page = PageQuery.of(2, 20);
        when(service.page(page, "new", "STAFF", true)).thenReturn(PageResult.of(List.of(v), 21, page));
        when(service.create(any())).thenReturn(v);

        ApiResponse<PageResult<AppUserAdminService.UserView>> listed =
                controller.list(2, 20, "new", "STAFF", true);
        assertThat(listed.data().items()).containsExactly(v);
        assertThat(listed.data().total()).isEqualTo(21);
        assertThat(listed.data().page()).isEqualTo(2);
        assertThat(listed.data().size()).isEqualTo(20);
        verify(service).page(page, "new", "STAFF", true);
        assertThat(controller.create(new UserAdminController.CreateUserRequest("newbie", "password123", "STAFF"))
                .data()).isEqualTo(v);
        verify(service).create(new AppUserAdminService.CreateCommand("newbie", "password123", "STAFF"));
    }

    @Test
    void mutationsUseCurrentUserAsActorAnd404WhenMissing() {
        UserContext.set(new UserPrincipal(1L, "ADMIN", Set.of("*")));
        AppUserAdminService.UserView v = view(2L, "STAFF", false);
        when(service.setEnabled(2L, false, 1L)).thenReturn(Optional.of(v));
        when(service.setRole(2L, "ADMIN", 1L)).thenReturn(Optional.empty());

        ResponseEntity<ApiResponse<AppUserAdminService.UserView>> enabled = controller.setEnabled(2L, false);
        assertThat(enabled.getStatusCode().value()).isEqualTo(200);
        assertThat(enabled.getBody().data().enabled()).isFalse();

        ResponseEntity<ApiResponse<AppUserAdminService.UserView>> missing = controller.setRole(
                2L, new UserAdminController.RoleRequest("ADMIN"));
        assertThat(missing.getStatusCode().value()).isEqualTo(404);
        verify(service).setRole(eq(2L), eq("ADMIN"), eq(1L));
    }
}
