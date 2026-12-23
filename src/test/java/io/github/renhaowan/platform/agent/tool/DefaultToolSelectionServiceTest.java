package io.github.renhaowan.platform.agent.tool;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.tool.impl.DefaultToolSelectionService;
import io.github.renhaowan.platform.agent.tool.impl.LexicalToolSelector;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

@ExtendWith(MockitoExtension.class)
class DefaultToolSelectionServiceTest {

    @Mock
    private ToolCatalogService toolCatalog;
    @Mock
    private ToolSelector businessSelector;
    @Mock
    private LexicalToolSelector lexicalSelector;

    private final ToolDescriptor business = new ToolDescriptor("search_rooms", "查询会议室",
            "{\"type\":\"object\"}", ToolOrigin.BUSINESS, List.of(), "booking", null, false, null);
    private final ToolDescriptor builtin = new ToolDescriptor("getMyCapabilities", "查看权限",
            "{\"type\":\"object\"}", ToolOrigin.BUILTIN, List.of("权限"), null, null, false, null);

    @org.mockito.InjectMocks
    private DefaultToolSelectionService service;

    @Test
    void combinesSelectedBusinessAndBuiltinDescriptorsThenMaterializesCallbacks() {
        ToolCallback businessCallback = callback("search_rooms");
        ToolCallback builtinCallback = callback("getMyCapabilities");
        when(toolCatalog.businessCandidates()).thenReturn(List.of(business));
        when(businessSelector.select("我有什么权限", List.of(business)))
                .thenReturn(Optional.of(List.of(business)));
        when(toolCatalog.builtinCandidates()).thenReturn(List.of(builtin));
        when(lexicalSelector.select("我有什么权限", List.of(builtin)))
                .thenReturn(List.of(builtin));
        when(toolCatalog.callbackOf(business)).thenReturn(businessCallback);
        when(toolCatalog.callbackOf(builtin)).thenReturn(builtinCallback);

        List<ToolCallback> selected = service.select("我有什么权限");

        org.assertj.core.api.Assertions.assertThat(selected)
                .extracting(t -> t.getToolDefinition().name())
                .containsExactly("search_rooms", "getMyCapabilities");
    }

    @Test
    void businessSelectorAbstainFallsBackToAllBusinessButNotUnmatchedBuiltins() {
        ToolCallback businessCallback = callback("search_rooms");
        when(toolCatalog.businessCandidates()).thenReturn(List.of(business));
        when(businessSelector.select("帮我订会议室", List.of(business))).thenReturn(Optional.empty());
        when(toolCatalog.builtinCandidates()).thenReturn(List.of(builtin));
        when(lexicalSelector.select("帮我订会议室", List.of(builtin))).thenReturn(List.of());
        when(toolCatalog.callbackOf(business)).thenReturn(businessCallback);

        List<ToolCallback> selected = service.select("帮我订会议室");

        org.assertj.core.api.Assertions.assertThat(selected)
                .extracting(t -> t.getToolDefinition().name())
                .containsExactly("search_rooms");
    }

    @Test
    void emptyCandidatesSkipSelectors() {
        when(toolCatalog.businessCandidates()).thenReturn(List.of());
        when(toolCatalog.builtinCandidates()).thenReturn(List.of());
        when(lexicalSelector.select(org.mockito.ArgumentMatchers.anyString(), anyList())).thenReturn(List.of());

        List<ToolCallback> selected = service.select("你好");

        org.assertj.core.api.Assertions.assertThat(selected).isEmpty();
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
