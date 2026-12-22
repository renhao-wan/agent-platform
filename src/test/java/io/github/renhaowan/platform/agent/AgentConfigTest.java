package io.github.renhaowan.platform.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.renhaowan.platform.agent.tool.ToolSelector;
import io.github.renhaowan.platform.agent.tool.ToolSelectorFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/** 工具路由装配：按名称查找 Factory，未知/重复名称启动即失败，缺失节点跳过。 */
class AgentConfigTest {

    @Test
    void assemblesHandlersByNameInConfiguredOrderAndSkipsUnavailableNodes() {
        AgentProperties properties = new AgentProperties();
        properties.setRoutingHandlers("first,disabled,second");
        properties.setRoutingToolCountThreshold(1);
        List<String> created = new ArrayList<>();
        ToolSelector abstain = (userText, allTools) -> Optional.empty();

        ToolSelector selector = new AgentConfig().toolSelector(properties, List.of(
                factory("first", Optional.of(abstain), created),
                factory("disabled", Optional.empty(), created),
                factory("second", Optional.of(abstain), created)));

        selector.select("订会议室", List.of(stub("booking")));

        assertThat(created).containsExactly("first", "disabled", "second");
    }

    @Test
    void unknownHandlerFailsFastAndListsRegisteredNames() {
        AgentProperties properties = new AgentProperties();
        properties.setRoutingHandlers("missing");

        assertThatThrownBy(() -> new AgentConfig().toolSelector(properties,
                List.of(factory("wattai", Optional.empty(), new ArrayList<>()))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing")
                .hasMessageContaining("wattai");
    }

    @Test
    void duplicateFactoryNamesFailFast() {
        AgentProperties properties = new AgentProperties();
        properties.setRoutingHandlers("dup");

        assertThatThrownBy(() -> new AgentConfig().toolSelector(properties, List.of(
                factory("dup", Optional.empty(), new ArrayList<>()),
                factory("dup", Optional.empty(), new ArrayList<>()))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重复");
    }

    private static ToolSelectorFactory factory(String name, Optional<ToolSelector> selector,
                                               List<String> created) {
        return new ToolSelectorFactory() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Optional<ToolSelector> create(AgentProperties properties) {
                created.add(name);
                return selector;
            }
        };
    }

    private static ToolCallback stub(String name) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description("desc " + name)
                        .inputSchema("{\"type\":\"object\",\"properties\":{}}").build();
            }

            @Override
            public String call(String toolInput) {
                return "ok";
            }
        };
    }
}
