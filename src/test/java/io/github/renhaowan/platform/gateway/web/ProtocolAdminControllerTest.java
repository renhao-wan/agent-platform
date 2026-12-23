package io.github.renhaowan.platform.gateway.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolContext;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolRegistry;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolResult;
import io.github.renhaowan.platform.common.GlobalExceptionHandler;
import io.github.renhaowan.platform.gateway.registry.ToolCatalogChangedEvent;
import io.github.renhaowan.platform.gateway.registry.ToolRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 统一工具目录与管理治理接口的 HTTP 契约。 */
class ProtocolAdminControllerTest {

    private final ToolRegistryService registry = mock(ToolRegistryService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final AgentProperties properties = new AgentProperties();
    private final BuiltinToolRegistry builtinTools = mock(BuiltinToolRegistry.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        properties.setGatewayId("gw1");
        when(builtinTools.loadedAt()).thenReturn(LocalDateTime.of(2026, 12, 23, 9, 0));
        mvc = MockMvcBuilders.standaloneSetup(
                        new ProtocolAdminController(registry, events, properties, builtinTools))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void listExposesCommonFieldsAndNestedBusinessDetail() throws Exception {
        ToolDefinition tool = tool();
        tool.setContractRequiredPermission("booking:cancel");
        tool.setPermissionOverridden(1);
        tool.setRequiredPermission("iot:read");
        tool.setContractRequireConfirm(0);
        tool.setConfirmOverridden(1);
        tool.setRequireConfirm(1);
        tool.setEnabled(0);
        when(registry.listAll("gw1", null, null, null)).thenReturn(List.of(tool));

        mvc.perform(get("/admin/tools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].origin").value("business"))
                .andExpect(jsonPath("$.data.items[0].parameters[0].name").value("id"))
                .andExpect(jsonPath("$.data.items[0].parameters[0].type").value("integer"))
                .andExpect(jsonPath("$.data.items[0].parameters[0].required").value(true))
                .andExpect(jsonPath("$.data.items[0].parameters[0].description").value("预订编号"))
                .andExpect(jsonPath("$.data.items[0].updatedAt").exists())
                .andExpect(jsonPath("$.data.items[0].business.requiredPermission").value("iot:read"))
                .andExpect(jsonPath("$.data.items[0].business.contractRequiredPermission").value("booking:cancel"))
                .andExpect(jsonPath("$.data.items[0].business.permissionOverridden").value(true))
                .andExpect(jsonPath("$.data.items[0].business.requireConfirm").value(true))
                .andExpect(jsonPath("$.data.items[0].business.confirmOverridden").value(true))
                .andExpect(jsonPath("$.data.items[0].business.enabled").value(false))
                .andExpect(jsonPath("$.data.items[0].business.sourceKey").value("booking"))
                .andExpect(jsonPath("$.data.items[0].business.operationKey").value("POST /api/bookings/{}/cancel"))
                .andExpect(jsonPath("$.data.items[0].business.operationId").value("cancel_booking"))
                .andExpect(jsonPath("$.data.items[0].builtin").doesNotExist())
                .andExpect(jsonPath("$.data.total").value(1));
    }

    @Test
    void listPassesFiltersToBusinessRegistryAndPaginatesMergedRows() throws Exception {
        List<ToolDefinition> tools = new ArrayList<>();
        for (int i = 0; i < 23; i++) {
            ToolDefinition tool = tool();
            tool.setName("cancel_" + i);
            tools.add(tool);
        }
        when(registry.listAll("gw1", "cancel", "booking", "enabled")).thenReturn(tools);

        mvc.perform(get("/admin/tools")
                        .param("page", "2").param("size", "20")
                        .param("keyword", "cancel").param("sourceKey", "booking").param("state", "enabled"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(23))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.items.length()").value(3));
    }

    @Test
    void listBuiltinUsesOnlyCommonFieldsWithoutBusinessDetail() throws Exception {
        BuiltinTool capabilities = builtin("platform__get_my_capabilities", "查看当前用户能力",
                "{\"type\":\"object\",\"properties\":{}}");
        BuiltinTool usage = builtin("platform__get_my_token_usage", "查看 Token 用量",
                "{\"type\":\"object\",\"properties\":{\"period\":{\"type\":\"string\","
                        + "\"enum\":[\"today\",\"7d\"],\"description\":\"统计范围\"}},"
                        + "\"required\":[\"period\"]}");
        when(builtinTools.tools()).thenReturn(List.of(capabilities, usage));

        mvc.perform(get("/admin/tools")
                        .param("type", "builtin").param("keyword", "token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("platform__get_my_token_usage"))
                .andExpect(jsonPath("$.data.items[0].origin").value("builtin"))
                .andExpect(jsonPath("$.data.items[0].parameters[0].name").value("period"))
                .andExpect(jsonPath("$.data.items[0].parameters[0].required").value(true))
                .andExpect(jsonPath("$.data.items[0].parameters[0].enumValues",
                        containsInAnyOrder("today", "7d")))
                .andExpect(jsonPath("$.data.items[0].updatedAt").exists())
                .andExpect(jsonPath("$.data.items[0].business").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].builtin").doesNotExist());
        verify(registry, never()).listAll(any(), any(), any(), any());
    }

    @Test
    void listMergesAndSortsBothOriginsByName() throws Exception {
        ToolDefinition business = tool();
        when(registry.listAll("gw1", null, null, null)).thenReturn(List.of(business));
        when(builtinTools.tools()).thenReturn(List.of(
                builtin("platform__get_my_capabilities", "查看当前用户能力", "{\"type\":\"object\"}")));

        mvc.perform(get("/admin/tools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].name").value("cancel_booking"))
                .andExpect(jsonPath("$.data.items[0].origin").value("business"))
                .andExpect(jsonPath("$.data.items[1].name").value("platform__get_my_capabilities"))
                .andExpect(jsonPath("$.data.items[1].origin").value("builtin"));
    }

    @Test
    void builtinRowsExcludedWhenBusinessOnlyFiltersApplied() throws Exception {
        when(registry.listAll("gw1", null, "booking", null)).thenReturn(List.of(tool()));
        when(builtinTools.tools()).thenReturn(List.of(
                builtin("platform__get_my_capabilities", "查看当前用户能力", "{\"type\":\"object\"}")));

        mvc.perform(get("/admin/tools").param("sourceKey", "booking"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].origin").value("business"));
    }

    @Test
    void invalidOriginTypeReturns400() throws Exception {
        mvc.perform(get("/admin/tools").param("type", "unknown"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void updatePolicyPassesModesAndPublishesCatalogChange() throws Exception {
        ToolDefinition updated = tool();
        updated.setEnabled(1);
        updated.setPermissionOverridden(1);
        updated.setRequiredPermission("iot:read");
        updated.setConfirmOverridden(1);
        updated.setRequireConfirm(1);
        when(registry.updatePolicy(any(), any())).thenReturn(Optional.of(updated));

        mvc.perform(put("/admin/tools/7/policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"permissionMode\":\"manual\","
                                + "\"requiredPermission\":\"iot:read\","
                                + "\"confirmMode\":\"manual\",\"requireConfirm\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.origin").value("business"))
                .andExpect(jsonPath("$.data.business.enabled").value(true))
                .andExpect(jsonPath("$.data.business.requiredPermission").value("iot:read"))
                .andExpect(jsonPath("$.data.business.requireConfirm").value(true));

        ArgumentCaptor<ToolRegistryService.ToolPolicyCommand> captor =
                ArgumentCaptor.forClass(ToolRegistryService.ToolPolicyCommand.class);
        verify(registry).updatePolicy(org.mockito.ArgumentMatchers.eq(7L), captor.capture());
        assertThat(captor.getValue().enabled()).isTrue();
        assertThat(captor.getValue().permissionMode()).isEqualTo("manual");
        assertThat(captor.getValue().requiredPermission()).isEqualTo("iot:read");
        assertThat(captor.getValue().confirmMode()).isEqualTo("manual");
        assertThat(captor.getValue().requireConfirm()).isTrue();
        verify(events).publishEvent(any(ToolCatalogChangedEvent.class));
    }

    @Test
    void updatePolicyMissingToolReturns404() throws Exception {
        when(registry.updatePolicy(any(), any())).thenReturn(Optional.empty());

        mvc.perform(put("/admin/tools/99/policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    void updatePolicyInvalidModeReturns400() throws Exception {
        when(registry.updatePolicy(any(), any()))
                .thenThrow(new IllegalArgumentException("permissionMode 只能是 contract 或 manual"));

        mvc.perform(put("/admin/tools/7/policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"permissionMode\":\"guess\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    private static BuiltinTool builtin(String name, String description, String schema) {
        return new BuiltinTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public String inputSchema() {
                return schema;
            }

            @Override
            public BuiltinToolResult execute(BuiltinToolContext context, String argumentsJson) {
                return BuiltinToolResult.ok("ok");
            }
        };
    }

    private static ToolDefinition tool() {
        ToolDefinition tool = new ToolDefinition();
        tool.setId(7L);
        tool.setGatewayId("gw1");
        tool.setName("cancel_booking");
        tool.setDescription("取消指定预订");
        tool.setHttpMethod("POST");
        tool.setUrlTemplate("http://h/api/bookings/{id}/cancel");
        tool.setOperationKey("POST /api/bookings/{}/cancel");
        tool.setOperationId("cancel_booking");
        tool.setInputSchema("{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"integer\","
                + "\"description\":\"预订编号\"}},\"required\":[\"id\"]}");
        tool.setSourceKey("booking");
        tool.setPresent(1);
        tool.setUpdatedAt(LocalDateTime.now());
        return tool;
    }
}
