package io.github.renhaowan.platform.agent.sse;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.agent.auth.UserContext;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.loop.AgentRunner;
import io.github.renhaowan.platform.agent.memory.AgentSessionService;
import io.github.renhaowan.platform.common.TraceContext;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 对话入口：POST /api/v1/chat（SSE 流式返回）。
 * ReAct 循环在独立线程池执行（不占用容器工作线程）。空闲期由
 * {@link AgentEventEmitter} 每 15 秒发一条 comment 保活（见 {@code sse-heartbeat-interval-ms}），
 * 确认等待与长生成期间不会因反向代理的 idle timeout 被断开。
 *
 * <p>【面试点：为什么禁用 Executors 工厂方法，显式 new ThreadPoolExecutor？】
 * <ul>
 *   <li>Executors.newFixedThreadPool / newSingleThreadExecutor 内部是<b>无界</b> LinkedBlockingQueue——
 *       每个对话要占用线程几十秒（等待 LLM/确认），流量一涨任务在队列里无限堆积，直接 OOM；</li>
 *   <li>Executors.newCachedThreadPool 最大线程数是 Integer.MAX_VALUE——突发流量会创建海量线程，线程栈 OOM。</li>
 *   <li>显式构造把全部参数摆到明面上，容量上限、拒绝行为都可控、可解释、可压测。</li>
 * </ul>
 *
 * <p>【面试点：ThreadPoolExecutor 七个参数】
 * <ol>
 *   <li>corePoolSize=4：常驻线程数（即使空闲也不回收，低于 4 个任务不进队列直接开线程）；</li>
 *   <li>maximumPoolSize=8：线程上限（队列满了才继续开到 8，而不是先扩线程——注意这个顺序反直觉）；</li>
 *   <li>keepAliveTime=60s + TimeUnit：非核心线程（第 5~8 个）空闲 60s 后回收；</li>
 *   <li>workQueue：容量 64 的有界队列，排队等线程的任务，<b>必须给界</b>否则失去拒绝保护；</li>
 *   <li>threadFactory：统一命名 agent-loop-N（排查线程 dump 一眼定位），daemon=true 不阻碍 JVM 退出；</li>
 *   <li>handler：拒绝策略，见下。</li>
 * </ol>
 *
 * <p>【面试点：拒绝策略为什么选 AbortPolicy？】
 * 队列满且线程满时：AbortPolicy 抛 RejectedExecutionException，本类 catch 后给用户一句
 * "系统繁忙"的 SSE 错误事件——<b>快速失败 + 明确反馈</b>。DiscardPolicy 是静默丢任务（用户连接悬死）；
 * CallerRunsPolicy 会让 Tomcat 工作线程亲自跑几十秒的对话循环，拖垮整个容器的吞吐。
 */
@Slf4j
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

    private final AgentRunner agentRunner;
    private final AgentSessionService sessionService;
    private final ObjectMapper objectMapper;
    private final SessionLockRegistry sessionLocks;
    private final AgentProperties properties;
    private final MeterRegistry meterRegistry;

    /** 循环执行线程池：带初始化的 final 字段，不参与 @RequiredArgsConstructor 生成的构造器。 */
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
        // 不再接收新任务，等待在跑的对话循环收尾（daemon 线程兜底，不会卡住 JVM 退出）
        executor.shutdown();
    }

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

        String sessionKey;
        if (request.sessionKey() == null || request.sessionKey().isBlank()) {
            sessionKey = sessionService.createSession(principal.uid(), principal.clientId());
        } else {
            sessionKey = request.sessionKey();
            if (!sessionService.ownsSession(sessionKey, principal.uid())) {
                // 归属校验失败：以 SSE 错误事件反馈，不启动对话循环（403 语义）
                recordRejected("forbidden");
                events.error("403 无权访问该会话：会话不属于当前用户");
                events.done();
                emitter.complete();
                return emitter;
            }
        }
        events.session(sessionKey);

        // 同一会话只跑一个循环：并发续聊会交错写历史，模型看到的消息顺序会错乱
        if (!sessionLocks.tryAcquire(sessionKey)) {
            recordRejected("session_locked");
            events.error("该会话正在处理中，请等待当前回复完成");
            events.done();
            emitter.complete();
            return emitter;
        }

        try {
            executor.execute(() -> {
                TraceContext.set(traceId);
                try {
                    agentRunner.run(sessionKey, request.message(), events, principal);
                    emitter.complete();
                } catch (Exception e) {
                    log.error("agent loop failed, session {}", sessionKey, e);
                    // 异常细节只进日志：SQL、类名、上游地址不该出现在客户端
                    events.error("内部错误，请稍后重试");
                    events.done();
                    emitter.complete();
                } finally {
                    TraceContext.clear();
                    sessionLocks.release(sessionKey);
                }
            });
        } catch (RejectedExecutionException e) {
            // AbortPolicy 拒绝（队列 64 + 线程 8 全满）：快速失败并给用户明确反馈
            recordRejected("executor_saturated");
            log.warn("chat rejected, executor saturated, session {}", sessionKey);
            sessionLocks.release(sessionKey);
            events.error("系统繁忙，请稍后重试");
            events.done();
            emitter.complete();
        }
        return emitter;
    }

    private void recordRejected(String reason) {
        meterRegistry.counter("platform.chat.rejected", "reason", reason).increment();
    }
}
