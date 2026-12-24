package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.common.ApiResponse;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class IdentityBindControllerTest {

    private final IdentityBindService service = mock(IdentityBindService.class);
    private final IdentityBindController controller = new IdentityBindController(service);

    @Test
    void inspectReturnsBindCodeView() {
        IdentityBindService.BindCodeView view = new IdentityBindService.BindCodeView(
                "feishu", "飞书", LocalDateTime.of(2026, 12, 24, 10, 10));
        when(service.inspect("code-1")).thenReturn(view);

        ApiResponse<IdentityBindService.BindCodeView> response = controller.inspect("code-1");

        assertThat(response.data()).isEqualTo(view);
        verify(service).inspect("code-1");
    }

    @Test
    void bindDelegatesUsernameAndPassword() {
        when(service.bind("code-1", "staff01", "pw")).thenReturn(new IdentityBindService.BindResult("staff01"));

        ApiResponse<IdentityBindService.BindResult> response = controller.bind(
                "code-1", new IdentityBindController.BindAccountRequest("staff01", "pw"));

        assertThat(response.data().username()).isEqualTo("staff01");
        verify(service).bind("code-1", "staff01", "pw");
    }
}
