package io.github.renhaowan.platform.feishu;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * 飞书事件幂等去重（单实例内存实现）：飞书在超时/网络抖动时会重投同一事件。
 * 同时记录 event_id 与 message_id，任一命中都视为重复；带 TTL 与容量上限防止无限增长。
 */
@Component
@Conditional(FeishuConfiguredCondition.class)
public class FeishuEventDeduplicator {

    private final long ttlMs;
    private final int maxEntries;
    private final LinkedHashMap<String, Long> seen = new LinkedHashMap<>();

    @Autowired
    public FeishuEventDeduplicator(FeishuProperties properties) {
        this(properties.getEventDedupTtlSeconds() * 1000L, properties.getEventDedupMaxEntries());
    }

    public FeishuEventDeduplicator(long ttlMs, int maxEntries) {
        this.ttlMs = Math.max(1000L, ttlMs);
        this.maxEntries = Math.max(16, maxEntries);
    }

    /** @return true 表示首次出现（应处理）；false 表示重复（应忽略）。 */
    public synchronized boolean firstSeen(String eventId, String messageId) {
        long now = System.currentTimeMillis();
        evictExpired(now);
        if (contains(eventId) || contains(messageId)) {
            return false;
        }
        put(eventId, now);
        put(messageId, now);
        while (seen.size() > maxEntries) {
            Iterator<String> it = seen.keySet().iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
        }
        return true;
    }

    private boolean contains(String key) {
        return key != null && !key.isBlank() && seen.containsKey(key);
    }

    private void put(String key, long now) {
        if (key != null && !key.isBlank()) {
            seen.put(key, now);
        }
    }

    private void evictExpired(long now) {
        Iterator<Map.Entry<String, Long>> it = seen.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> entry = it.next();
            if (now - entry.getValue() >= ttlMs) {
                it.remove();
            } else {
                // LinkedHashMap 按插入顺序，碰到未过期项即可停止
                break;
            }
        }
    }
}
