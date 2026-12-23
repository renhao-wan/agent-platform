package io.github.renhaowan.platform.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.tool.impl.DefaultToolSelectionService;
import java.util.List;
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
    private ToolCatalogService toolCatalog;

    @InjectMocks
    private DefaultToolSelectionService service;

    @Test
    void exposesAllCandidatesInOneUnifiedChannel() {
        ToolDescriptor business = new ToolDescriptor("booking__search_rooms", "查询会议室",
                "{\"type\":\"object\"}", ToolOrigin.BUSINESS, null);
        ToolDescriptor builtin = new ToolDescriptor("platform__get_my_capabilities", "查看权限",
                "{\"type\":\"object\"}", ToolOrigin.BUILTIN, null);
        ToolCallback businessCallback = callback("booking__search_rooms");
        ToolCallback builtinCallback = callback("platform__get_my_capabilities");
        when(toolCatalog.candidates()).thenReturn(List.of(business, builtin));
        when(toolCatalog.callbackOf(business)).thenReturn(businessCallback);
        when(toolCatalog.callbackOf(builtin)).thenReturn(builtinCallback);

        List<ToolCallback> selected = service.select("我有什么权限");

        assertThat(selected)
                .extracting(t -> t.getToolDefinition().name())
                .containsExactly("booking__search_rooms", "platform__get_my_capabilities");
    }

    @Test
    void returnsEmptyWhenNoCandidateAvailable() {
        when(toolCatalog.candidates()).thenReturn(List.of());

        assertThat(service.select("你好")).isEmpty();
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
