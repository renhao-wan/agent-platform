package io.github.renhaowan.platform.agent.confirm.impl;

import io.github.renhaowan.platform.agent.confirm.ConfirmManager;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** ConfirmManager 接口实现：每个确认项是一个状态对象，避免 pending 与 future 两张表分开清理。 */
@Slf4j
@Service
public class ConfirmManagerImpl implements ConfirmManager {

    private static final long CLOSED_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    private record Pending(PendingCall call, CompletableFuture<Boolean> future) {
    }

    private final Map<String, Pending> pendings = new ConcurrentHashMap<>();

    @Override
    public String request(String sessionKey, long userId, String toolName, String argumentsJson) {
        String token = UUID.randomUUID().toString();
        Pending pending = new Pending(new PendingCall(userId, sessionKey, toolName, argumentsJson),
                new CompletableFuture<>());
        pendings.put(token, pending);
        return token;
    }

    @Override
    public Boolean await(String token, int timeoutSeconds) {
        return await(token, timeoutSeconds, () -> false);
    }

    @Override
    public Boolean await(String token, int timeoutSeconds, BooleanSupplier closed) {
        Pending pending = pendings.get(token);
        if (pending == null) {
            return false;
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.max(0, timeoutSeconds));
        try {
            while (true) {
                if (closed != null && closed.getAsBoolean()) {
                    log.debug("confirm cancelled because connection closed: {}", token);
                    return false;
                }
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0) {
                    log.warn("confirm timeout, treat as rejected: {}", token);
                    return false;
                }
                try {
                    return pending.future().get(Math.min(remainingNanos, CLOSED_POLL_NANOS),
                            TimeUnit.NANOSECONDS);
                } catch (TimeoutException ignored) {
                    // 分片等待，期间检查连接是否已断开
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            return false;
        } finally {
            // 正常完成与超时/关闭/中断都在返回前清理；用 remove(token, pending) 避免误删同 token 新项
            pendings.remove(token, pending);
        }
    }

    @Override
    public boolean complete(String token, boolean approved) {
        Pending pending = pendings.get(token);
        if (pending == null) {
            return false;
        }
        // 先唤醒等待者再移除：反过来会在"确认已生效"与"await 读 map"之间留一个窗口，
        // 极快点击可能被当成拒绝
        if (!pending.future().complete(approved)) {
            return false;
        }
        pendings.remove(token, pending);
        return true;
    }

    @Override
    public PendingCall pendingOf(String token) {
        Pending pending = pendings.get(token);
        return pending == null ? null : pending.call();
    }
}
