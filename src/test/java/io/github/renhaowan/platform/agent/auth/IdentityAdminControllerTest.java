package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.common.ApiResponse;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class IdentityAdminControllerTest {

    private final UserIdentityService service = mock(UserIdentityService.class);
    private final IdentityAdminController controller = new IdentityAdminController(service);

    @Test
    void listCanFilterByProvider() {
        UserIdentityService.IdentityView view = new UserIdentityService.IdentityView(
                1L, "feishu", "ou_1", 7L, LocalDateTime.of(2026, 12, 19, 10, 0));
        when(service.list("feishu")).thenReturn(List.of(view));

        assertThat(controller.list("feishu").data()).containsExactly(view);
    }

    @Test
    void bindMapsExternalIdentityToPlatformUser() {
        UserIdentityService.IdentityView view = new UserIdentityService.IdentityView(
                1L, "feishu", "ou_1", 7L, LocalDateTime.of(2026, 12, 19, 10, 0));
        when(service.bind("feishu", "ou_1", 7L)).thenReturn(view);

        ApiResponse<UserIdentityService.IdentityView> response =
                controller.bind("feishu", "ou_1", new IdentityAdminController.BindRequest(7L));

        assertThat(response.data().userId()).isEqualTo(7L);
        verify(service).bind("feishu", "ou_1", 7L);
    }

    @Test
    void unbindMissingIdentityYields404() {
        when(service.unbind("feishu", "ou_missing")).thenReturn(false);

        ResponseEntity<ApiResponse<Void>> response = controller.unbind("feishu", "ou_missing");

        assertThat(response.getStatusCode().value()).isEqualTo(404);
    }
}
