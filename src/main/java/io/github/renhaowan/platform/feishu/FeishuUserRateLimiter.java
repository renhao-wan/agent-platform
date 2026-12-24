package io.github.renhaowan.platform.feishu;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * 同一飞书用户入站消息限流（滑动 1 秒窗口，默认 5 条/秒）：
 * 飞书对同用户发消息有 5 QPS 限制，超速消息直接丢弃（打日志），避免触发平台频控或放大成卡片 API 风暴。
 * 单实例内存实现，与 SessionLockRegistry / ConfirmManager 的部署前提一致；周期性清掉长时间沉默用户，
 * 避免用户集合只增不减。
 */
@Component
@Conditional(FeishuConfiguredCondition.class)
public class FeishuUserRateLimiter {

    private static final long WINDOW_MS = 1000L;
    private static final long SWEEP_INTERVAL_MS = 60_000L;

    private final int maxPerSecond;
    private final long noticeCooldownMs;
    private final Map<String, Deque<Long>> windows = new LinkedHashMap<>();
    private final Map<String, Long> lastNotifiedAtMs = new LinkedHashMap<>();
    private long lastSweepMs;
    private boolean swept;

    @Autowired
    public FeishuUserRateLimiter(FeishuProperties properties) {
        this(properties.getInboundMaxMessagesPerSecondPerUser(),
                properties.getRateLimitNoticeCooldownSeconds() * 1000L);
    }

    public FeishuUserRateLimiter(int maxPerSecond) {
        this(maxPerSecond, 10_000L);
    }

    FeishuUserRateLimiter(int maxPerSecond, long noticeCooldownMs) {
        this.maxPerSecond = Math.max(1, maxPerSecond);
        this.noticeCooldownMs = Math.max(0L, noticeCooldownMs);
    }

    public synchronized boolean allow(String openId, long nowMs) {
        if (openId == null || openId.isBlank()) {
            return false;
        }
        sweepIdleWindowsIfDue(nowMs);
        Deque<Long> window = windows.computeIfAbsent(openId, k -> new ArrayDeque<>());
        while (!window.isEmpty() && nowMs - window.peekFirst() >= WINDOW_MS) {
            window.pollFirst();
        }
        if (window.size() >= maxPerSecond) {
            return false;
        }
        window.addLast(nowMs);
        return true;
    }

    /** 该用户本次超速是否应提示（冷却期内只提示一次，避免放大成消息风暴）。 */
    public synchronized boolean allowNotice(String openId, long nowMs) {
        if (openId == null || openId.isBlank()) {
            return false;
        }
        Long last = lastNotifiedAtMs.get(openId);
        if (last != null && nowMs - last < noticeCooldownMs) {
            return false;
        }
        lastNotifiedAtMs.put(openId, nowMs);
        return true;
    }

    private void sweepIdleWindowsIfDue(long nowMs) {
        if (swept && nowMs - lastSweepMs < SWEEP_INTERVAL_MS) {
            return;
        }
        lastSweepMs = nowMs;
        swept = true;
        Iterator<Map.Entry<String, Deque<Long>>> it = windows.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Deque<Long>> entry = it.next();
            Deque<Long> window = entry.getValue();
            if (window.isEmpty() || nowMs - window.peekLast() >= WINDOW_MS) {
                it.remove();
                lastNotifiedAtMs.remove(entry.getKey());
            }
        }
    }

    synchronized int trackedUsers() {
        return windows.size();
    }
}
