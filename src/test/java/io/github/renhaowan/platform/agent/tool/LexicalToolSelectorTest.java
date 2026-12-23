package io.github.renhaowan.platform.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.renhaowan.platform.agent.memory.impl.HistoryRecallTool;
import io.github.renhaowan.platform.agent.tool.builtin.BuiltinTool;
import io.github.renhaowan.platform.agent.tool.builtin.impl.GetMyCapabilitiesTool;
import io.github.renhaowan.platform.agent.tool.builtin.impl.GetMyTokenUsageTool;
import io.github.renhaowan.platform.agent.tool.builtin.impl.ListMySystemsTool;
import io.github.renhaowan.platform.agent.tool.impl.LexicalToolSelector;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 统一描述的词面选择策略：命中才返回，未命中返回空集，不随全量清单回落。 */
class LexicalToolSelectorTest {

    private final LexicalToolSelector selector = new LexicalToolSelector();
    private final List<ToolDescriptor> tools = List.<BuiltinTool>of(
                    new GetMyCapabilitiesTool(null, null),
                    new ListMySystemsTool(null, null, null, null, null),
                    new GetMyTokenUsageTool(null),
                    new HistoryRecallTool(null, null))
            .stream().map(ToolDescriptor::fromBuiltin).toList();

    private List<String> selected(String text) {
        return selector.select(text, tools).stream().map(ToolDescriptor::name).toList();
    }

    @Test
    void capabilityQuestionSelectsOnlyCapabilityTool() {
        assertThat(selected("我有什么权限")).containsExactly("getMyCapabilities");
        assertThat(selected("你能做什么")).containsExactly("getMyCapabilities");
    }

    @Test
    void usageQuestionSelectsOnlyUsageTool() {
        assertThat(selected("我的 token 用了多少")).containsExactly("getMyTokenUsage");
        assertThat(selected("我的额度还剩多少")).containsExactly("getMyTokenUsage");
    }

    @Test
    void systemQuestionSelectsOnlySystemTool() {
        assertThat(selected("平台接了哪些业务系统")).containsExactly("listMySystems");
        assertThat(selected("怎么绑定报销")).containsExactly("listMySystems");
    }

    @Test
    void historyQuestionSelectsOnlyRecallTool() {
        assertThat(selected("我之前是不是看过 B305")).containsExactly("recallHistory");
        assertThat(selected("刚才聊过的内容找一下")).containsExactly("recallHistory");
        assertThat(selected("我前面说过的内容呢")).containsExactly("recallHistory");
    }

    @Test
    void unrelatedBusinessOrGreetingExposesNoBuiltin() {
        assertThat(selected("帮我订一间会议室")).isEmpty();
        assertThat(selected("你好")).isEmpty();
    }

    @Test
    void selectorAlsoWorksOnBusinessDescriptorsUsingTriggerKeywords() {
        ToolDescriptor business = new ToolDescriptor("cancel_booking", "取消指定预订",
                "{}", ToolOrigin.BUSINESS, List.of("退订"), "booking", null, true, null);

        assertThat(selector.select("帮我退订明天的会议室", List.of(business)))
                .extracting(ToolDescriptor::name).containsExactly("cancel_booking");
    }
}
