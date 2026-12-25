package io.github.renhaowan.platform.agent.chat;

import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.event.AgentEventListener;
import io.github.renhaowan.platform.agent.loop.AgentRunner;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.agent.sse.SessionLockRegistry;
import io.github.renhaowan.platform.common.TraceContext;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 对话轮次的统一调度：会话归属校验、同会话互斥、独立线程池、traceId 跨线程与拒绝指标。
 * 控制台 SSE（{@code ChatController}）与飞书适配器都走这里，只在事件消费者和完成回调上不同。
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class ChatTurnService {

    public enum RejectedReason {
        FORBIDDEN("forbidden"),
        SESSION_LOCKED("session_locked"),
        EXECUTOR_SATURATED("executor_saturated");

        private final String label;

        RejectedReason(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** accepted=false 时错误与结束事件已发给消费者，调用方无需再处理。 */
    public record SubmitResult(boolean accepted, String sessionKey, RejectedReason rejectedReason) {
    }

    private final AgentRunner agentRunner;
    private final AgentSessionService sessionService;
    private final SessionLockRegistry sessionLocks;
    private final ApiClientService apiClientService;
    private final MeterRegistry meterRegistry;

    /** 循环执行线程池：参数见 ChatController 历史注释（核心 4 / 上限 8 / 队列 64 / AbortPolicy）。 */
    private final ThreadPoolExecutor executor = newLoopExecutor();

    private static ThreadPoolExecutor newLoopExecutor() {
        AtomicInteger seq = new AtomicInteger();
        return new ThreadPoolExecutor(
                4, 8, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(64),
                r -> {
                    Thread thread = new Thread(r, "agent-loop-" + seq.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }

    public SubmitResult submit(UserPrincipal principal, String requestedSessionKey, String message,
                               AgentEventListener events, Runnable onFinished) {
        // 对话领域的统一入口：停用的调用方（console/feishu/第三方）不能开始或继续任何对话轮次
        apiClientService.requireEnabled(principal.clientId());
        String traceId = TraceContext.currentTraceId();
        if (traceId == null || traceId.isBlank()) {
            traceId = TraceContext.newTraceId();
        }

        String sessionKey;
        if (requestedSessionKey == null || requestedSessionKey.isBlank()) {
            sessionKey = sessionService.createSession(principal.uid(), principal.clientId());
        } else {
            sessionKey = requestedSessionKey;
            if (!sessionService.ownsSession(sessionKey, principal.uid())) {
                recordRejected(RejectedReason.FORBIDDEN);
                events.error("403 无权访问该会话：会话不属于当前用户");
                events.done();
                finishSafely(onFinished);
                return new SubmitResult(false, sessionKey, RejectedReason.FORBIDDEN);
            }
        }
        events.session(sessionKey);

        if (!sessionLocks.tryAcquire(sessionKey)) {
            recordRejected(RejectedReason.SESSION_LOCKED);
            events.error("该会话正在处理中，请等待当前回复完成");
            events.done();
            finishSafely(onFinished);
            return new SubmitResult(false, sessionKey, RejectedReason.SESSION_LOCKED);
        }

        final String finalTraceId = traceId;
        try {
            executor.execute(() -> {
                TraceContext.set(finalTraceId);
                try {
                    agentRunner.run(sessionKey, message, events, principal);
                } catch (Exception e) {
                    log.error("agent loop failed, session {}", sessionKey, e);
                    events.error("内部错误，请稍后重试");
                    events.done();
                } finally {
                    try {
                        finishSafely(onFinished);
                    } finally {
                        TraceContext.clear();
                        sessionLocks.release(sessionKey);
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            recordRejected(RejectedReason.EXECUTOR_SATURATED);
            log.warn("chat rejected, executor saturated, session {}", sessionKey);
            sessionLocks.release(sessionKey);
            events.error("系统繁忙，请稍后重试");
            events.done();
            finishSafely(onFinished);
            return new SubmitResult(false, sessionKey, RejectedReason.EXECUTOR_SATURATED);
        }
        return new SubmitResult(true, sessionKey, null);
    }

    private void recordRejected(RejectedReason reason) {
        meterRegistry.counter("platform.chat.rejected", "reason", reason.label()).increment();
    }

    private static void finishSafely(Runnable onFinished) {
        if (onFinished == null) {
            return;
        }
        try {
            onFinished.run();
        } catch (Exception e) {
            log.warn("chat finish callback failed: {}", e.getMessage());
        }
    }
}
