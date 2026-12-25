package io.github.renhaowan.platform.agent.chat;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.CallerDisabledException;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.event.AgentEventListener;
import io.github.renhaowan.platform.agent.loop.AgentRunner;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.agent.sse.SessionLockRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 对话领域入口的调用方启停闸门：停用的调用方不能开始或继续任何对话轮次。 */
class ChatTurnServiceTest {

    private final AgentRunner runner = mock(AgentRunner.class);
    private final AgentSessionService sessionService = mock(AgentSessionService.class);
    private final ApiClientService apiClientService = mock(ApiClientService.class);
    private final ChatTurnService service = new ChatTurnService(
            runner, sessionService, new SessionLockRegistry(), apiClientService, new SimpleMeterRegistry());

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    void disabledCallerCannotStartTurn() {
        UserPrincipal principal = UserPrincipal.businessOnly(1L, "STAFF", Set.of(), Set.of());
        doThrow(new CallerDisabledException("console")).when(apiClientService).requireEnabled("console");

        assertThatThrownBy(() -> service.submit(principal, null, "你好", mock(AgentEventListener.class), () -> { }))
                .isInstanceOf(CallerDisabledException.class);
        verifyNoInteractions(runner, sessionService);
    }

    @Test
    void enabledCallerIsCheckedBeforeSessionIsCreated() {
        UserPrincipal principal = UserPrincipal.businessOnly(1L, "STAFF", Set.of(), Set.of()).withClientId("feishu");
        doThrow(new CallerDisabledException("feishu")).when(apiClientService).requireEnabled("feishu");

        assertThatThrownBy(() -> service.submit(principal, "session-1", "你好",
                mock(AgentEventListener.class), () -> { }))
                .isInstanceOf(CallerDisabledException.class);
        verify(apiClientService).requireEnabled("feishu");
        verify(sessionService, never()).createSession(1L, "feishu");
        verifyNoInteractions(runner);
    }
}
