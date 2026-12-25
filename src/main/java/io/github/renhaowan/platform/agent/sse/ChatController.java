package io.github.renhaowan.platform.agent.sse;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.agent.auth.UserContext;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.chat.ChatTurnService;
import io.github.renhaowan.platform.common.TraceContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 对话入口：POST /api/v1/chat（SSE 流式返回）。
 * ReAct 循环的调度（线程池、会话锁、归属校验）在 {@link ChatTurnService}，本类只负责
 * HTTP/SSE 壳：建 emitter、挂保活与完成回调、把事件流交给统一调度。
 */
@RequiredArgsConstructor
@RestController
public class ChatController {

    public record ChatRequest(
            @jakarta.validation.constraints.Pattern(
                    regexp = "^$|^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
                    message = "sessionKey 必须是 UUID")
            String sessionKey,
            @NotBlank(message = "消息不能为空")
            @jakarta.validation.constraints.Size(max = 8000, message = "消息不能超过 8000 字")
            String message) {
    }

    private final ChatTurnService chatTurnService;
    private final ObjectMapper objectMapper;
    private final AgentProperties properties;

    @PostMapping(path = "/api/v1/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@RequestBody @Valid ChatRequest request) {
        // HTTP 线程的 MDC 不会跨线程池：先取出 traceId，进 agent-loop 线程后重新放进 MDC
        String traceId = TraceContext.currentTraceId();
        SseEmitter emitter = new SseEmitter(15 * 60_000L);
        AgentEventEmitter events = new AgentEventEmitter(
                emitter, objectMapper, properties.getSseHeartbeatIntervalMs(), traceId);
        emitter.onCompletion(events::close);
        emitter.onTimeout(events::close);
        emitter.onError(e -> events.close());

        // ThreadLocal 不跨线程池：在 HTTP 线程把身份取出，之后全程显式传参
        UserPrincipal principal = UserContext.get();
        try {
            chatTurnService.submit(principal, request.sessionKey(), request.message(), events, emitter::complete);
        } catch (RuntimeException e) {
            // 提交即被拒绝（如调用方已停用）：关闭保活并交给全局异常处理（503 服务暂不可用）
            events.close();
            throw e;
        }
        return emitter;
    }
}
