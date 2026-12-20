package io.github.renhaowan.platform.feishu;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * 同一飞书用户入站消息限流（滑动 1 秒窗口，默认 5 条/秒）：
 * 飞书对同用户发消息有 5 QPS 限制，超速消息直接丢弃（打日志），避免触发平台频控或放大成卡片 API 风暴。
 * 单实例内存实现，与 SessionLockRegistry / ConfirmManager 的部署前提一致。
 */
public class FeishuUserRateLimiter {

    private final int maxPerSecond;
    private final Map<String, Deque<Long>> windows = new HashMap<>();

    public FeishuUserRateLimiter(int maxPerSecond) {
        this.maxPerSecond = Math.max(1, maxPerSecond);
    }

    public synchronized boolean allow(String openId, long nowMs) {
        if (openId == null || openId.isBlank()) {
            return false;
        }
        Deque<Long> window = windows.computeIfAbsent(openId, k -> new ArrayDeque<>());
        while (!window.isEmpty() && nowMs - window.peekFirst() >= 1000L) {
            window.pollFirst();
        }
        if (window.size() >= maxPerSecond) {
            return false;
        }
        window.addLast(nowMs);
        return true;
    }
}
