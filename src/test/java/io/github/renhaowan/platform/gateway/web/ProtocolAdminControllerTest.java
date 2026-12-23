package io.github.renhaowan.platform.gateway.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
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
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.gateway.registry.ToolCatalogChangedEvent;
import io.github.renhaowan.platform.gateway.registry.ToolRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 工具治理管理接口的 HTTP 契约。 */
class ProtocolAdminControllerTest {

    private final ToolRegistryService registry = mock(ToolRegistryService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final AgentProperties properties = new AgentProperties();
    private final BuiltinToolRegistry builtinTools = mock(BuiltinToolRegistry.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        properties.setGatewayId("gw1");
        mvc = MockMvcBuilders.standaloneSetup(
                        new ProtocolAdminController(registry, events, properties, builtinTools))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void listExposesEffectiveAndSourceValues() throws Exception {
        ToolDefinition tool = tool();
        tool.setContractRequiredPermission("booking:cancel");
        tool.setPermissionOverridden(1);
        tool.setRequiredPermission("iot:read");
        tool.setContractRequireConfirm(0);
        tool.setConfirmOverridden(1);
        tool.setRequireConfirm(1);
        tool.setEnabled(0);
        PageQuery page = PageQuery.of(1, 10);
        when(registry.pageAll("gw1", page, null, null, null))
                .thenReturn(PageResult.of(List.of(tool), 1, page));

        mvc.perform(get("/admin/tools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].requiredPermission").value("iot:read"))
                .andExpect(jsonPath("$.data.items[0].contractRequiredPermission").value("booking:cancel"))
                .andExpect(jsonPath("$.data.items[0].permissionOverridden").value(true))
                .andExpect(jsonPath("$.data.items[0].requireConfirm").value(true))
                .andExpect(jsonPath("$.data.items[0].confirmOverridden").value(true))
                .andExpect(jsonPath("$.data.items[0].enabled").value(false))
                .andExpect(jsonPath("$.data.total").value(1));
    }

    @Test
    void listPassesPagingAndFiltersToRegistry() throws Exception {
        PageQuery page = PageQuery.of(2, 20);
        when(registry.pageAll("gw1", page, "cancel", "booking", "enabled"))
                .thenReturn(PageResult.of(List.of(tool()), 23, page));

        mvc.perform(get("/admin/tools")
                        .param("page", "2").param("size", "20")
                        .param("keyword", "cancel").param("sourceKey", "booking").param("state", "enabled"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(23))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.size").value(20));
    }

    @Test
    void listBuiltinToolsIsReadOnlyDeclarationView() throws Exception {
        BuiltinTool tool = builtin("getMyCapabilities", "查看当前用户能力",
                "{\"type\":\"object\"}", Set.of("能力", "权限"));
        when(builtinTools.tools()).thenReturn(List.of(tool));

        mvc.perform(get("/admin/tools/builtin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("getMyCapabilities"))
                .andExpect(jsonPath("$.data.items[0].description").value("查看当前用户能力"))
                .andExpect(jsonPath("$.data.items[0].inputSchema").value("{\"type\":\"object\"}"))
                .andExpect(jsonPath("$.data.items[0].selectionKeywords",
                        containsInAnyOrder("能力", "权限")))
                .andExpect(jsonPath("$.data.items[0].parameters").isEmpty());
    }

    @Test
    void listBuiltinToolsFiltersByKeywordAndPagesWithStructuredParameters() throws Exception {
        BuiltinTool capabilities = builtin("getMyCapabilities", "查看当前用户能力",
                "{\"type\":\"object\"}", Set.of("能力", "权限"));
        BuiltinTool usage = builtin("getMyTokenUsage", "查看 Token 用量",
                "{\"type\":\"object\",\"properties\":{\"period\":{\"type\":\"string\","
                        + "\"enum\":[\"today\",\"7d\"],\"description\":\"统计范围\"}},"
                        + "\"required\":[\"period\"]}",
                Set.of("token", "用量"));
        when(builtinTools.tools()).thenReturn(List.of(capabilities, usage));

        mvc.perform(get("/admin/tools/builtin")
                        .param("keyword", "token").param("page", "1").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("getMyTokenUsage"))
                .andExpect(jsonPath("$.data.items[0].parameters[0].name").value("period"))
                .andExpect(jsonPath("$.data.items[0].parameters[0].type").value("string"))
                .andExpect(jsonPath("$.data.items[0].parameters[0].required").value(true))
                .andExpect(jsonPath("$.data.items[0].parameters[0].description").value("统计范围"))
                .andExpect(jsonPath("$.data.items[0].parameters[0].enumValues",
                        containsInAnyOrder("today", "7d")));

        mvc.perform(get("/admin/tools/builtin").param("keyword", "不存在"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.items").isEmpty());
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
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.requiredPermission").value("iot:read"))
                .andExpect(jsonPath("$.data.requireConfirm").value(true));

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

    private static BuiltinTool builtin(String name, String description, String schema,
                                       Set<String> keywords) {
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
            public Set<String> selectionKeywords() {
                return keywords;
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
        tool.setSourceKey("booking");
        tool.setPresent(1);
        tool.setUpdatedAt(LocalDateTime.now());
        return tool;
    }
}
