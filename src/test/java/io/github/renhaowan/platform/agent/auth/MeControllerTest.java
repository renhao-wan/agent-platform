package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.github.renhaowan.platform.common.ApiResponse;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MeControllerTest {

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    @Test
    void returnsCurrentPrincipalIdentityAndBothPermissionDomains() {
        UserContext.set(new UserPrincipal(7L, "zhang",
                Set.of("USER_ADMIN"), Set.of("STAFF"),
                Set.of("admin:users"), Set.of("booking:list")));

        MeController.MeView view = new MeController(mock(PasswordService.class)).me();

        assertThat(view.uid()).isEqualTo(7L);
        assertThat(view.username()).isEqualTo("zhang");
        assertThat(view.platformRoles()).containsExactly("USER_ADMIN");
        assertThat(view.businessRoles()).containsExactly("STAFF");
        assertThat(view.platformPermissions()).containsExactly("admin:users");
        assertThat(view.businessPermissions()).containsExactly("booking:list");
    }

    @Test
    void changePasswordDelegatesCurrentUserAndReturnsOk() {
        UserContext.set(UserPrincipal.platformOnly(7L, "zhang", Set.of(), Set.of()));
        PasswordService passwordService = mock(PasswordService.class);
        MeController controller = new MeController(passwordService);

        ApiResponse<Void> response = controller.changePassword(
                new MeController.ChangePasswordRequest("oldpass123", "newpass456"));

        assertThat(response.code()).isZero();
        verify(passwordService).changeOwnPassword(7L, "oldpass123", "newpass456");
    }
}
