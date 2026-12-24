package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class IdentityAdminControllerTest {

    private final UserIdentityService service = mock(UserIdentityService.class);
    private final IdentityAdminController controller = new IdentityAdminController(service);

    @Test
    void listPassesPageProviderAndKeyword() {
        UserIdentityService.IdentityView view = new UserIdentityService.IdentityView(
                1L, "feishu", "ou_1", 7L, "staff01", "张三", "manual",
                LocalDateTime.of(2026, 12, 19, 10, 0));
        PageQuery page = PageQuery.of(1, 10);
        when(service.page(page, "feishu", "ou_1")).thenReturn(PageResult.of(List.of(view), 1, page));

        ApiResponse<PageResult<UserIdentityService.IdentityView>> response =
                controller.list("feishu", "ou_1", 1, 10);

        assertThat(response.data().items()).containsExactly(view);
        assertThat(response.data().total()).isEqualTo(1);
        verify(service).page(page, "feishu", "ou_1");
    }

    @Test
    void bindMapsExternalIdentityToPlatformUser() {
        UserIdentityService.IdentityView view = new UserIdentityService.IdentityView(
                1L, "feishu", "ou_1", 7L, "staff01", "张三", "manual",
                LocalDateTime.of(2026, 12, 19, 10, 0));
        when(service.bind("feishu", "ou_1", 7L)).thenReturn(view);

        ApiResponse<UserIdentityService.IdentityView> response =
                controller.bind("feishu", "ou_1", new IdentityAdminController.BindRequest(7L));

        assertThat(response.data().userId()).isEqualTo(7L);
        verify(service).bind("feishu", "ou_1", 7L);
    }

    @Test
    void refreshProfileDelegatesToService() {
        UserIdentityService.IdentityView view = new UserIdentityService.IdentityView(
                1L, "feishu", "ou_1", 7L, "staff01", "张三", "manual",
                LocalDateTime.of(2026, 12, 24, 10, 0));
        when(service.refreshProfile("feishu", "ou_1")).thenReturn(view);

        ApiResponse<UserIdentityService.IdentityView> response = controller.refreshProfile("feishu", "ou_1");

        assertThat(response.data().displayName()).isEqualTo("张三");
        verify(service).refreshProfile("feishu", "ou_1");
    }

    @Test
    void providersAreListedForDynamicBindingPage() {
        UserIdentityService.ProviderView local = new UserIdentityService.ProviderView(
                "platform", "平台账号", false, "随账号创建", "无需填写", true, false);
        UserIdentityService.ProviderView feishu = new UserIdentityService.ProviderView(
                "feishu", "飞书", true, null, "飞书 open_id", false, true);
        when(service.providers()).thenReturn(List.of(local, feishu));

        ApiResponse<List<UserIdentityService.ProviderView>> response = controller.providers();

        assertThat(response.data()).containsExactly(local, feishu);
        verify(service).providers();
    }

    @Test
    void unbindMissingIdentityYields404() {
        when(service.unbind("feishu", "ou_missing")).thenReturn(false);

        ResponseEntity<ApiResponse<Void>> response = controller.unbind("feishu", "ou_missing");

        assertThat(response.getStatusCode().value()).isEqualTo(404);
    }
}
