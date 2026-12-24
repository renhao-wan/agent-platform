package io.github.renhaowan.platform.agent.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.tool.builtin.impl.GetMyTokenUsageTool;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class GetMyTokenUsageToolTest {

    @Mock
    private AgentSessionService sessionService;

    private final UserPrincipal user = UserPrincipal.businessOnly(7L, "staff01", java.util.Set.of(), java.util.Set.of());

    @Test
    void defaultsToTodayAndReportsOwnUsage() {
        when(sessionService.usageOfUser(7L, LocalDate.now().atStartOfDay()))
                .thenReturn(new AgentSessionService.UsageSummary(100, 20, 120, 3));

        BuiltinToolResult result = new GetMyTokenUsageTool(sessionService)
                .execute(new BuiltinToolContext("s1", user), "{}");

        assertThat(result.isError()).isFalse();
        assertThat(result.text()).contains("今天", "模型调用次数：3", "输入 Token：100",
                "输出 Token：20", "合计 Token：120", "仅统计当前平台用户本人");
    }

    @Test
    void sevenDaysUsesCalendarWindowStartingSixDaysAgo() {
        when(sessionService.usageOfUser(7L, LocalDate.now().minusDays(6).atStartOfDay()))
                .thenReturn(new AgentSessionService.UsageSummary(10, 5, 15, 1));

        BuiltinToolResult result = new GetMyTokenUsageTool(sessionService)
                .execute(new BuiltinToolContext("s1", user), "{\"period\":\"7d\"}");

        assertThat(result.text()).contains("最近 7 天", "合计 Token：15");
    }

    @Test
    void currentSessionRequiresOwnership() {
        when(sessionService.ownsSession("s1", 7L)).thenReturn(true);
        when(sessionService.usageOf("s1"))
                .thenReturn(new AgentSessionService.UsageSummary(30, 10, 40, 2));

        BuiltinToolResult result = new GetMyTokenUsageTool(sessionService)
                .execute(new BuiltinToolContext("s1", user), "{\"period\":\"current_session\"}");

        assertThat(result.isError()).isFalse();
        assertThat(result.text()).contains("当前会话", "合计 Token：40");
    }

    @Test
    void foreignCurrentSessionIsRejected() {
        when(sessionService.ownsSession("s1", 7L)).thenReturn(false);

        BuiltinToolResult result = new GetMyTokenUsageTool(sessionService)
                .execute(new BuiltinToolContext("s1", user), "{\"period\":\"current_session\"}");

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("只能查询自己的当前会话");
    }

    @Test
    void invalidPeriodOrArgumentsReturnUsageHint() {
        assertThat(new GetMyTokenUsageTool(sessionService)
                .execute(new BuiltinToolContext("s1", user), "{\"period\":\"year\"}").isError()).isTrue();
        assertThat(new GetMyTokenUsageTool(sessionService)
                .execute(new BuiltinToolContext("s1", user), "not-json").text()).contains("参数无效");
    }
}
