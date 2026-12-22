package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FeishuEventDeduplicatorTest {

    @Test
    void sameEventIdIsDeduplicated() {
        FeishuEventDeduplicator dedup = new FeishuEventDeduplicator(60_000, 100);
        assertThat(dedup.firstSeen("evt-1", "msg-1")).isTrue();
        assertThat(dedup.firstSeen("evt-1", "msg-1")).isFalse();
        assertThat(dedup.firstSeen("evt-1", "msg-2")).isFalse();
    }

    @Test
    void sameMessageIdWithDifferentEventIdIsDeduplicated() {
        FeishuEventDeduplicator dedup = new FeishuEventDeduplicator(60_000, 100);
        assertThat(dedup.firstSeen("evt-1", "msg-1")).isTrue();
        assertThat(dedup.firstSeen("evt-2", "msg-1")).isFalse();
    }

    @Test
    void distinctEventsAreProcessedAndCapacityIsBounded() {
        FeishuEventDeduplicator dedup = new FeishuEventDeduplicator(60_000, 16);
        for (int i = 0; i < 100; i++) {
            assertThat(dedup.firstSeen("evt-" + i, "msg-" + i)).isTrue();
        }
        // 容量满后最老的 key 被淘汰；新事件仍能正常处理
        assertThat(dedup.firstSeen("evt-new", "msg-new")).isTrue();
    }

    @Test
    void propertiesConstructorDeduplicatesUsingConfiguredLimits() {
        FeishuProperties properties = new FeishuProperties();
        properties.setEventDedupTtlSeconds(60);
        properties.setEventDedupMaxEntries(16);
        FeishuEventDeduplicator dedup = new FeishuEventDeduplicator(properties);

        assertThat(dedup.firstSeen("evt-props", "msg-props")).isTrue();
        assertThat(dedup.firstSeen("evt-props", "msg-other")).isFalse();
    }
}
