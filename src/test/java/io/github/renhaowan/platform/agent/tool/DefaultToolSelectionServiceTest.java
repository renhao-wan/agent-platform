package io.github.renhaowan.platform.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolContext;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolRegistry;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolResult;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinToolSelector;
import io.github.renhaowan.platform.agent.tool.impl.DefaultToolSelectionService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

@ExtendWith(MockitoExtension.class)
class DefaultToolSelectionServiceTest {

    @Mock
    private DynamicToolRegistry toolRegistry;
    @Mock
    private ToolSelector toolSelector;
    @Mock
    private BuiltinToolRegistry builtinToolRegistry;
    @Mock
    private BuiltinToolSelector builtinToolSelector;
    @InjectMocks
    private DefaultToolSelectionService service;

    private final BuiltinTool builtin = new BuiltinTool() {
        @Override
        public String name() {
            return "getMyCapabilities";
        }

        @Override
        public String description() {
            return "查看权限";
        }

        @Override
        public String inputSchema() {
            return "{}";
        }

        @Override
        public BuiltinToolResult execute(BuiltinToolContext context, String argumentsJson) {
            return BuiltinToolResult.ok("ok");
        }
    };

    @Test
    void combinesSelectedBusinessToolsWithOnlyMatchedBuiltins() {
        ToolCallback business = callback("search_rooms");
        when(toolRegistry.callbacks()).thenReturn(List.of(business));
        when(toolSelector.select("我有什么权限", List.of(business)))
                .thenReturn(Optional.of(List.of(business)));
        when(builtinToolRegistry.tools()).thenReturn(List.of(builtin));
        when(builtinToolSelector.select("我有什么权限", List.of(builtin))).thenReturn(List.of(builtin));

        List<ToolCallback> selected = service.select("我有什么权限");

        assertThat(selected).extracting(t -> t.getToolDefinition().name())
                .containsExactly("search_rooms", "getMyCapabilities");
    }

    @Test
    void businessSelectorFallbackStillExcludesUnmatchedBuiltins() {
        ToolCallback business = callback("search_rooms");
        when(toolRegistry.callbacks()).thenReturn(List.of(business));
        when(toolSelector.select("帮我订会议室", List.of(business))).thenReturn(Optional.empty());
        when(builtinToolRegistry.tools()).thenReturn(List.of(builtin));
        when(builtinToolSelector.select("帮我订会议室", List.of(builtin))).thenReturn(List.of());

        List<ToolCallback> selected = service.select("帮我订会议室");

        assertThat(selected).extracting(t -> t.getToolDefinition().name())
                .containsExactly("search_rooms");
    }

    private static ToolCallback callback(String name) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description("desc").inputSchema("{}").build();
            }

            @Override
            public String call(String toolInput) {
                return "ok";
            }
        };
    }
}
