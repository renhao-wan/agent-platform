package io.github.renhaowan.platform.gateway.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.gateway.mapping.UserMappingService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class UserMappingAdminControllerTest {

    private final UserMappingService service = mock(UserMappingService.class);
    private final UserMappingAdminController controller = new UserMappingAdminController(service);

    @Test
    void listPassesSourcePageAndKeyword() {
        UserMappingService.MappingView view = new UserMappingService.MappingView(
                1L, "booking", 7L, "101", LocalDateTime.of(2026, 12, 19, 10, 0));
        PageQuery page = PageQuery.of(1, 10);
        when(service.page("booking", page, "101")).thenReturn(PageResult.of(List.of(view), 1, page));

        ApiResponse<PageResult<UserMappingService.MappingView>> response = controller.list("booking", "101", 1, 10);

        assertThat(response.data().items()).containsExactly(view);
        assertThat(response.data().total()).isEqualTo(1);
        verify(service).page("booking", page, "101");
    }

    @Test
    void upsertUsesPathVariablesAsMappingKey() {
        UserMappingService.MappingView view = new UserMappingService.MappingView(
                1L, "booking", 7L, "emp-7", LocalDateTime.of(2026, 12, 19, 10, 0));
        when(service.upsert("booking", 7L, "emp-7")).thenReturn(view);

        ApiResponse<UserMappingService.MappingView> response =
                controller.upsert("booking", 7L, new UserMappingAdminController.UpsertRequest("emp-7"));

        assertThat(response.data().externalUserId()).isEqualTo("emp-7");
        verify(service).upsert("booking", 7L, "emp-7");
    }

    @Test
    void deleteMissingMappingYields404() {
        when(service.delete("booking", 7L)).thenReturn(false);

        ResponseEntity<ApiResponse<Void>> response = controller.delete("booking", 7L);

        assertThat(response.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void csvImportIsDelegated() {
        when(service.importCsv("booking,7,101")).thenReturn(
                new UserMappingService.ImportResult(1, 0, List.of()));

        assertThat(controller.importCsv("booking,7,101").data().imported()).isEqualTo(1);
    }
}
