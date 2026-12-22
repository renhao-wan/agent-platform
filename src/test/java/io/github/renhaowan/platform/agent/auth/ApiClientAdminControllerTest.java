package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class ApiClientAdminControllerTest {

    private final ApiClientService clients = mock(ApiClientService.class);
    private final AgentSessionService sessions = mock(AgentSessionService.class);
    private final ApiClientAdminController controller = new ApiClientAdminController(clients, sessions);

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
    void sessionsAndUsageAreQueriedByCaller() {
        when(sessions.listSessionsByClient("feishu-app")).thenReturn(List.of(
                new AgentSessionService.ClientSessionView("sk-1", 7L, "feishu-app",
                        LocalDateTime.of(2026, 12, 19, 10, 0))));
        when(sessions.usageOfClient("feishu-app")).thenReturn(
                new AgentSessionService.UsageSummary(100, 20, 120, 2));

        assertThat(controller.sessions("feishu-app").data()).hasSize(1);
        assertThat(controller.usage("feishu-app").data().totalTokens()).isEqualTo(120);
    }
}
