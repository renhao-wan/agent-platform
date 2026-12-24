package io.github.renhaowan.platform.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.renhaowan.platform.agent.auth.JwtService;
import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 工具目录端点（HTTP 层）：鉴权范围、统一来源清单，以及服务凭证不出边界。
 */
@SpringBootTest(properties = {
        "spring.sql.init.mode=never",
        "platform.rbac.seed-on-startup=false"
})
@AutoConfigureMockMvc
class ToolCatalogControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private DynamicToolRegistry dynamicToolRegistry;

    @MockitoBean
    private RbacService rbacService;

    @Test
    void toolsWithoutTokenRejectedWith401() throws Exception {
        mockMvc.perform(get("/api/v1/tools"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void toolsListIsServedToAuthenticatedUser() throws Exception {
        when(dynamicToolRegistry.descriptors())
                .thenReturn(List.of(business("search_rooms", "查询指定时间段可用的会议室", null)));
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                UserPrincipal.businessOnly(7L, "STAFF", Set.of(), Set.of())));

        mockMvc.perform(get("/api/v1/tools")
                        .header("Authorization", "Bearer " + jwtService.issue(7L, "console")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("search_rooms"))
                .andExpect(jsonPath("$[0].description").value("查询指定时间段可用的会议室"));
    }

    @Test
    void toolsListExposesOnlyBriefFields() throws Exception {
        when(dynamicToolRegistry.descriptors())
                .thenReturn(List.of(business("cancel_booking", "取消指定预订", "booking:cancel")));
        when(rbacService.loadPrincipal(1L)).thenReturn(Optional.of(
                UserPrincipal.platformOnly(1L, "ADMIN", Set.of("ADMIN"), Set.of("*"))));

        String body = mockMvc.perform(get("/api/v1/tools")
                        .header("Authorization", "Bearer " + jwtService.issue(1L, "console")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("cancel_booking"))
                .andExpect(jsonPath("$[0].requiredPermission").value("booking:cancel"))
                .andReturn().getResponse().getContentAsString();

        // 给前端看的工具清单只出 name/description/requiredPermission，来源、地址与鉴权信息都不出边界
        assertThat(body).doesNotContain("sourceKey").doesNotContain("urlTemplate")
                .doesNotContain("httpMethod").doesNotContain("urlTemplate")
                .doesNotContain("X-Service-Key");
    }

    @Test
    void toolsListIncludesUnifiedBuiltinCapabilities() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                UserPrincipal.businessOnly(7L, "STAFF", Set.of(), Set.of())));

        mockMvc.perform(get("/api/v1/tools")
                        .header("Authorization", "Bearer " + jwtService.issue(7L, "console")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.name == 'platform__get_my_capabilities')]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.name == 'platform__recall_history')]").isNotEmpty());
    }

    private static ToolDescriptor business(String name, String description, String requiredPermission) {
        return new ToolDescriptor(name, description, "{\"type\":\"object\",\"properties\":{}}",
                ToolOrigin.BUSINESS, requiredPermission);
    }
}
