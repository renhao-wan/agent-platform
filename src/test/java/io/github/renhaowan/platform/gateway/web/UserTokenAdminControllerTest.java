package io.github.renhaowan.platform.gateway.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.renhaowan.platform.common.GlobalExceptionHandler;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 管理端个人令牌查看与撤销：只列状态/后台用户名，不返回令牌；不存在返回 404。 */
class UserTokenAdminControllerTest {

    private final UserTokenService service = mock(UserTokenService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new UserTokenAdminController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void listReturnsPagedBindingsWithoutAnyTokenField() throws Exception {
        PageQuery page = PageQuery.of(2, 20);
        when(service.page("iot", null, page, "staff", "INVALID")).thenReturn(PageResult.of(
                List.of(new UserTokenService.BindingView(
                        1L, "iot", 42L, "staff01", "zhang", "INVALID", "业务系统返回 401（令牌失效）",
                        LocalDateTime.of(2026, 12, 20, 10, 0), LocalDateTime.of(2026, 12, 20, 9, 0),
                        LocalDateTime.of(2026, 12, 20, 10, 5))), 21, page));

        String body = mvc.perform(get("/admin/user-tokens")
                        .param("sourceKey", "iot").param("page", "2").param("size", "20")
                        .param("keyword", "staff").param("status", "INVALID"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].sourceKey").value("iot"))
                .andExpect(jsonPath("$.data.items[0].platformUsername").value("staff01"))
                .andExpect(jsonPath("$.data.items[0].backendUsername").value("zhang"))
                .andExpect(jsonPath("$.data.items[0].status").value("INVALID"))
                .andExpect(jsonPath("$.data.items[0].statusReason").value("业务系统返回 401（令牌失效）"))
                .andExpect(jsonPath("$.data.total").value(21))
                .andExpect(jsonPath("$.data.page").value(2))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("tokenCiphertext").doesNotContain("enc:v1");
    }

    @Test
    void revokeExistingBindingReturnsOkAndMissingReturns404() throws Exception {
        when(service.revoke("iot", 42L)).thenReturn(true);
        mvc.perform(delete("/admin/user-tokens/iot/42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        verify(service).revoke("iot", 42L);

        when(service.revoke("iot", 99L)).thenReturn(false);
        mvc.perform(delete("/admin/user-tokens/iot/99"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }
}
