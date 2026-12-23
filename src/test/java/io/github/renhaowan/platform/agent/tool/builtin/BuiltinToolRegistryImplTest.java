package io.github.renhaowan.platform.agent.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.renhaowan.platform.agent.tool.builtin.impl.BuiltinToolRegistryImpl;
import io.github.renhaowan.platform.common.PlatformToolNames;
import java.util.List;
import org.junit.jupiter.api.Test;

class BuiltinToolRegistryImplTest {

    @Test
    void registersReservedToolsAndDispatchesByName() {
        BuiltinToolRegistryImpl registry = new BuiltinToolRegistryImpl(List.of(
                stub(PlatformToolNames.RECALL_HISTORY, "ok"),
                stub(PlatformToolNames.GET_MY_CAPABILITIES, "cap")));

        assertThat(registry.handles("platform__recall_history")).isTrue();
        assertThat(registry.handles("create")).isFalse();
        assertThat(registry.tools()).extracting(BuiltinTool::name)
                .containsExactly("platform__get_my_capabilities", "platform__recall_history");
        assertThat(registry.execute("platform__get_my_capabilities", new BuiltinToolContext("s1", null), "{}").text())
                .isEqualTo("cap");
    }

    @Test
    void executionFailureBecomesTextWithoutLeakingInternalMessage() {
        BuiltinToolRegistryImpl registry = new BuiltinToolRegistryImpl(List.of(
                new BuiltinTool() {
                    @Override
                    public String name() {
                        return PlatformToolNames.RECALL_HISTORY;
                    }

                    @Override
                    public String description() {
                        return "broken";
                    }

                    @Override
                    public String inputSchema() {
                        return "{}";
                    }

                    @Override
                    public BuiltinToolResult execute(BuiltinToolContext context, String argumentsJson) {
                        throw new IllegalStateException("db password leaked");
                    }
                }));

        BuiltinToolResult result = registry.execute("platform__recall_history", new BuiltinToolContext("s1", null), "{}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("暂不可用").doesNotContain("db password");
    }

    @Test
    void rejectsDuplicateOrUnregisteredBuiltinNames() {
        assertThatThrownBy(() -> new BuiltinToolRegistryImpl(List.of(
                stub(PlatformToolNames.RECALL_HISTORY, "a"),
                stub(PlatformToolNames.RECALL_HISTORY, "b"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重复");

        assertThatThrownBy(() -> new BuiltinToolRegistryImpl(List.of(stub("notReserved", "a"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RESERVED");
    }

    private static BuiltinTool stub(String name, String output) {
        return new BuiltinTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return "desc";
            }

            @Override
            public String inputSchema() {
                return "{}";
            }

            @Override
            public BuiltinToolResult execute(BuiltinToolContext context, String argumentsJson) {
                return BuiltinToolResult.ok(output);
            }
        };
    }
}
