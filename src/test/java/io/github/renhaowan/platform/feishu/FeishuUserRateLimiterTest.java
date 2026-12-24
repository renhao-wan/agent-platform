package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FeishuUserRateLimiterTest {

    @Test
    void enforcesPerUserSlidingWindow() {
        FeishuUserRateLimiter limiter = new FeishuUserRateLimiter(2);

        assertThat(limiter.allow("ou_a", 0L)).isTrue();
        assertThat(limiter.allow("ou_a", 100L)).isTrue();
        assertThat(limiter.allow("ou_a", 200L)).isFalse();
        assertThat(limiter.allow("ou_b", 200L)).isTrue();
        assertThat(limiter.allow("ou_a", 1000L)).isTrue();
    }

    @Test
    void rejectsBlankUser() {
        FeishuUserRateLimiter limiter = new FeishuUserRateLimiter(5);

        assertThat(limiter.allow(null, 0L)).isFalse();
        assertThat(limiter.allow("  ", 0L)).isFalse();
        assertThat(limiter.trackedUsers()).isZero();
    }

    @Test
    void periodicSweepEvictsIdleUsers() {
        FeishuUserRateLimiter limiter = new FeishuUserRateLimiter(1);

        limiter.allow("ou_a", 1000L);
        limiter.allow("ou_b", 1001L);
        assertThat(limiter.trackedUsers()).isEqualTo(2);

        limiter.allow("ou_c", 62_000L);

        assertThat(limiter.trackedUsers()).isEqualTo(1);
    }

    @Test
    void propertiesConstructorUsesConfiguredLimit() {
        FeishuProperties properties = new FeishuProperties();
        properties.setInboundMaxMessagesPerSecondPerUser(1);
        FeishuUserRateLimiter limiter = new FeishuUserRateLimiter(properties);

        assertThat(limiter.allow("ou_a", 0L)).isTrue();
        assertThat(limiter.allow("ou_a", 100L)).isFalse();
    }

    @Test
    void limitNoticeIsCooledDownPerUser() {
        FeishuUserRateLimiter limiter = new FeishuUserRateLimiter(1, 10_000L);

        assertThat(limiter.allowNotice("ou_a", 1000L)).isTrue();
        assertThat(limiter.allowNotice("ou_a", 2000L)).isFalse();
        assertThat(limiter.allowNotice("ou_b", 2000L)).isTrue();
        assertThat(limiter.allowNotice("ou_a", 12_000L)).isTrue();
    }
}
