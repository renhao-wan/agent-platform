package io.github.renhaowan.platform.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolContext;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolRegistry;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolResult;
import io.github.renhaowan.platform.agent.tool.impl.DefaultToolCatalogService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.tool.ToolCallback;

@ExtendWith(MockitoExtension.class)
class DefaultToolCatalogServiceTest {

    @Mock
    private DynamicToolRegistry dynamicToolRegistry;
    @Mock
    private BuiltinToolRegistry builtinToolRegistry;

    @Test
    void mergesBusinessAndBuiltinDescriptorsAndFindsByName() {
        ToolDescriptor business = new ToolDescriptor("booking__search_rooms", "查询可用会议室",
                "{\"type\":\"object\"}", ToolOrigin.BUSINESS, null);
        BuiltinTool builtin = builtin("platform__get_my_capabilities", "查看权限");
        when(dynamicToolRegistry.descriptors()).thenReturn(List.of(business));
        when(builtinToolRegistry.tools()).thenReturn(List.of(builtin));

        ToolCatalogService catalog = new DefaultToolCatalogService(dynamicToolRegistry, builtinToolRegistry);

        assertThat(catalog.candidates()).extracting(ToolDescriptor::name)
                .containsExactly("booking__search_rooms", "platform__get_my_capabilities");
        assertThat(catalog.find("platform__get_my_capabilities")).map(ToolDescriptor::origin)
                .contains(ToolOrigin.BUILTIN);
        assertThat(catalog.find("missing")).isEmpty();
    }

    @Test
    void callbackMaterializesModelDescriptionAndNeverExecutes() {
        ToolDescriptor business = new ToolDescriptor("booking__cancel_booking", "取消指定预订",
                "{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"integer\"}}}",
                ToolOrigin.BUSINESS, "booking:cancel");
        ToolCatalogService catalog = new DefaultToolCatalogService(dynamicToolRegistry, builtinToolRegistry);

        ToolCallback callback = catalog.callbackOf(business);

        assertThat(callback.getToolDefinition().name()).isEqualTo("booking__cancel_booking");
        assertThat(callback.getToolDefinition().description())
                .isEqualTo("取消指定预订（此操作需要 booking:cancel 权限）");
        assertThat(callback.getToolDefinition().inputSchema()).contains("id");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> callback.call("{\"id\":1}"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void confirmFlagDelegatesToBusinessRegistryOnly() {
        when(dynamicToolRegistry.requireConfirm("booking__cancel_booking")).thenReturn(true);
        when(dynamicToolRegistry.requireConfirm("platform__recall_history")).thenReturn(false);
        ToolCatalogService catalog = new DefaultToolCatalogService(dynamicToolRegistry, builtinToolRegistry);

        assertThat(catalog.requireConfirm("booking__cancel_booking")).isTrue();
        assertThat(catalog.requireConfirm("platform__recall_history")).isFalse();
        assertThat(catalog.requireConfirm(null)).isFalse();
    }

    private static BuiltinTool builtin(String name, String description) {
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
                return "{\"type\":\"object\",\"properties\":{}}";
            }

            @Override
            public BuiltinToolResult execute(BuiltinToolContext context, String argumentsJson) {
                return BuiltinToolResult.ok("ok");
            }
        };
    }
}
