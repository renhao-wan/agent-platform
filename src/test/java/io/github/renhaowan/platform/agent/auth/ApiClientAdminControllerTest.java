package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class ApiClientAdminControllerTest {

    private final ApiClientService clients = mock(ApiClientService.class);
    private final AgentSessionService sessions = mock(AgentSessionService.class);
    private final AppUserMapper userMapper = mock(AppUserMapper.class);
    private final ApiClientAdminController controller = new ApiClientAdminController(clients, sessions, userMapper);

    @Test
    void createReturnsOneTimeSecret() {
        ApiClientService.ClientView view = new ApiClientService.ClientView(
                "feishu-app", "飞书适配器", "client-secret", "调用方密钥", true, true, true, true, LocalDateTime.of(2026, 12, 19, 10, 0));
        when(clients.create("feishu-app", "飞书适配器"))
                .thenReturn(new ApiClientService.CreatedClient(view, "one-time-secret"));

        ApiClientService.CreatedClient result = controller.create(
                new ApiClientAdminController.CreateClientRequest("feishu-app", "飞书适配器")).data();

        assertThat(result.secret()).isEqualTo("one-time-secret");
        assertThat(result.client().clientId()).isEqualTo("feishu-app");
    }

    @Test
    void unknownClientCannotBeToggled() {
        when(clients.setEnabled("ghost", false)).thenReturn(false);

        ResponseEntity<?> response = controller.setEnabled("ghost", false);

        assertThat(response.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void deleteUnknownClientReturns404AndKnownReturns200() {
        when(clients.delete("ghost")).thenReturn(false);
        when(clients.delete("crm-portal")).thenReturn(true);

        assertThat(controller.delete("ghost").getStatusCode().value()).isEqualTo(404);
        assertThat(controller.delete("crm-portal").getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void sessionsAndUsageAreQueriedByCaller() {
        when(sessions.listSessionsByClient("feishu-app")).thenReturn(List.of(
                new AgentSessionService.ClientSessionView("sk-1", "查报销单", 7L, "feishu-app",
                        LocalDateTime.of(2026, 12, 19, 10, 0))));
        AppUser user = new AppUser();
        user.setId(7L);
        user.setUsername("admin");
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(user));
        when(sessions.usageOfClient("feishu-app")).thenReturn(
                new AgentSessionService.UsageSummary(100, 20, 120, 2));

        assertThat(controller.sessions("feishu-app").data()).singleElement()
                .satisfies(view -> {
                    assertThat(view.title()).isEqualTo("查报销单");
                    assertThat(view.username()).isEqualTo("admin");
                });
        assertThat(controller.usage("feishu-app").data().totalTokens()).isEqualTo(120);
    }

    @Test
    void usageTrendReturnsDailyPoints() {
        when(sessions.usageTrendOfClient("feishu-app", 14)).thenReturn(
                new AgentSessionService.UsageTrend(14, List.of(
                        new AgentSessionService.UsageDailyPoint("2026-12-19", 2, 100, 20, 120))));

        AgentSessionService.UsageTrend trend = controller.usageTrend("feishu-app", 14).data();

        assertThat(trend.days()).isEqualTo(14);
        assertThat(trend.points()).singleElement()
                .satisfies(point -> assertThat(point.totalTokens()).isEqualTo(120));
    }

    @Test
    void platformUsageTrendReturnsAllCallerPoints() {
        when(sessions.platformUsageTrend(14)).thenReturn(
                new AgentSessionService.UsageTrend(14, List.of(
                        new AgentSessionService.UsageDailyPoint("2026-12-19", 3, 200, 40, 240))));

        AgentSessionService.UsageTrend trend = controller.platformUsageTrend(14).data();

        assertThat(trend.points()).singleElement()
                .satisfies(point -> assertThat(point.calls()).isEqualTo(3));
    }
}
