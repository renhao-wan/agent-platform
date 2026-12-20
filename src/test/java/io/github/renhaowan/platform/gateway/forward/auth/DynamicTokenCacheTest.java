package io.github.renhaowan.platform.gateway.forward.auth;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.renhaowan.platform.gateway.credential.SourceCredentialChangedEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class DynamicTokenCacheTest {

    private static final String SOURCE = "booking";
    private static final String PURPOSE = "invoke";

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-20T00:00:00Z");

        void advanceMillis(long millis) {
            now = now.plusMillis(millis);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void concurrentCallersShareSingleLoginAttempt() throws Exception {
        MutableClock clock = new MutableClock();
        DynamicTokenCache cache = new DynamicTokenCache(clock);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Supplier<DynamicTokenCache.TokenResult> loader = () -> {
            int call = calls.incrementAndGet();
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return DynamicTokenCache.TokenResult.ok("token-" + call, "refresh-1");
        };

        List<Future<DynamicTokenCache.TokenResult>> futures = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> cache.getOrFetch(SOURCE, PURPOSE, 3600, 60, loader)));
            }
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            for (Future<DynamicTokenCache.TokenResult> future : futures) {
                DynamicTokenCache.TokenResult result = future.get(5, TimeUnit.SECONDS);
                assertThat(result.success()).isTrue();
                assertThat(result.accessToken()).isEqualTo("token-1");
                assertThat(result.refreshToken()).isEqualTo("refresh-1");
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void cachedTokenIsReusedUntilRefreshWindowThenReloaded() {
        MutableClock clock = new MutableClock();
        DynamicTokenCache cache = new DynamicTokenCache(clock);
        AtomicInteger calls = new AtomicInteger();
        Supplier<DynamicTokenCache.TokenResult> loader =
                () -> DynamicTokenCache.TokenResult.ok("token-" + calls.incrementAndGet(), null);

        DynamicTokenCache.TokenResult first =
                cache.getOrFetch(SOURCE, PURPOSE, 100, 10, loader);
        assertThat(first.accessToken()).isEqualTo("token-1");

        clock.advanceMillis(80_000);
        assertThat(cache.getOrFetch(SOURCE, PURPOSE, 100, 10, loader).accessToken()).isEqualTo("token-1");
        assertThat(calls.get()).isEqualTo(1);

        // 进入提前刷新窗口（100s - 10s = 90s）后重新获取
        clock.advanceMillis(15_000);
        assertThat(cache.getOrFetch(SOURCE, PURPOSE, 100, 10, loader).accessToken()).isEqualTo("token-2");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void concurrentRefreshesShareOneRefreshAndReuseUpdatedToken() throws Exception {
        MutableClock clock = new MutableClock();
        DynamicTokenCache cache = new DynamicTokenCache(clock);
        AtomicInteger calls = new AtomicInteger();
        cache.getOrFetch(SOURCE, PURPOSE, 3600, 60,
                () -> DynamicTokenCache.TokenResult.ok("old-token", "refresh-1"));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        java.util.function.Function<DynamicTokenCache.CachedToken, DynamicTokenCache.TokenResult> refresher =
                existing -> {
                    int call = calls.incrementAndGet();
                    entered.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    assertThat(existing).isNotNull();
                    assertThat(existing.refreshToken()).isEqualTo("refresh-1");
                    return DynamicTokenCache.TokenResult.ok("new-token", "refresh-2");
                };

        List<Future<DynamicTokenCache.TokenResult>> futures = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> cache.refresh(SOURCE, PURPOSE, 3600, 60, "old-token", refresher)));
            }
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            for (Future<DynamicTokenCache.TokenResult> future : futures) {
                assertThat(future.get(5, TimeUnit.SECONDS).accessToken()).isEqualTo("new-token");
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(calls.get()).isEqualTo(1);
        // 后续普通 apply 直接拿到刷新后的令牌，不再登录
        assertThat(cache.getOrFetch(SOURCE, PURPOSE, 3600, 60,
                () -> DynamicTokenCache.TokenResult.ok("should-not-be-called", null)).accessToken())
                .isEqualTo("new-token");
        // 已经刷新过：其他仍带旧令牌的并发 401 直接复用新令牌
        assertThat(cache.refresh(SOURCE, PURPOSE, 3600, 60, "old-token",
                existing -> DynamicTokenCache.TokenResult.failure("should-not-run")).accessToken())
                .isEqualTo("new-token");
    }

    @Test
    void credentialChangeEventInvalidatesCachedTokensImmediately() {
        MutableClock clock = new MutableClock();
        DynamicTokenCache cache = new DynamicTokenCache(clock);
        AtomicInteger calls = new AtomicInteger();
        Supplier<DynamicTokenCache.TokenResult> loader =
                () -> DynamicTokenCache.TokenResult.ok("token-" + calls.incrementAndGet(), null);

        cache.getOrFetch(SOURCE, PURPOSE, 3600, 60, loader);
        assertThat(cache.cachedEntryCount()).isEqualTo(1);

        cache.onCredentialChanged(new SourceCredentialChangedEvent(SOURCE, "invoke", 2L));

        assertThat(cache.cachedEntryCount()).isZero();
        assertThat(cache.getOrFetch(SOURCE, PURPOSE, 3600, 60, loader).accessToken()).isEqualTo("token-2");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void invalidationDuringInFlightLoginDoesNotServeStaleToken() throws Exception {
        MutableClock clock = new MutableClock();
        DynamicTokenCache cache = new DynamicTokenCache(clock);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger blockFirst = new AtomicInteger(1);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<DynamicTokenCache.TokenResult> first = pool.submit(() -> cache.getOrFetch(SOURCE, PURPOSE, 3600, 60,
                    () -> {
                        int call = calls.incrementAndGet();
                        if (blockFirst.getAndSet(0) == 1) {
                            entered.countDown();
                            try {
                                release.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        return DynamicTokenCache.TokenResult.ok("stale-token-" + call, null);
                    }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            cache.onCredentialChanged(new SourceCredentialChangedEvent(SOURCE, "invoke", 2L));
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).accessToken()).isEqualTo("stale-token-1");
        } finally {
            pool.shutdownNow();
        }

        DynamicTokenCache.TokenResult next = cache.getOrFetch(SOURCE, PURPOSE, 3600, 60,
                () -> {
                    calls.incrementAndGet();
                    return DynamicTokenCache.TokenResult.ok("fresh-token", null);
                });
        assertThat(next.accessToken()).isEqualTo("fresh-token");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void failedLoginIsSharedByConcurrentWaitersAndNotCached() throws Exception {
        MutableClock clock = new MutableClock();
        DynamicTokenCache cache = new DynamicTokenCache(clock);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Supplier<DynamicTokenCache.TokenResult> loader = () -> {
            calls.incrementAndGet();
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return DynamicTokenCache.TokenResult.failure("登录失败");
        };

        List<Future<DynamicTokenCache.TokenResult>> futures = new ArrayList<>();
        CountDownLatch started = new CountDownLatch(4);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    started.countDown();
                    return cache.getOrFetch(SOURCE, PURPOSE, 3600, 60, loader);
                }));
            }
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(100);
            release.countDown();
            for (Future<DynamicTokenCache.TokenResult> future : futures) {
                DynamicTokenCache.TokenResult result = future.get(5, TimeUnit.SECONDS);
                assertThat(result.success()).isFalse();
                assertThat(result.error()).isEqualTo("登录失败");
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(calls.get()).isEqualTo(1);
        assertThat(cache.cachedEntryCount()).isZero();
    }

    @Test
    void cacheKeysAreIsolatedByPurposeWithinSameSource() {
        MutableClock clock = new MutableClock();
        DynamicTokenCache cache = new DynamicTokenCache(clock);
        AtomicInteger calls = new AtomicInteger();
        Supplier<DynamicTokenCache.TokenResult> loader =
                () -> DynamicTokenCache.TokenResult.ok("token-" + calls.incrementAndGet(), null);

        String invoke = cache.getOrFetch(SOURCE, "invoke", 3600, 60, loader).accessToken();
        String fetch = cache.getOrFetch(SOURCE, "contract-fetch", 3600, 60, loader).accessToken();

        assertThat(invoke).isEqualTo("token-1");
        assertThat(fetch).isEqualTo("token-2");
        assertThat(cache.cachedEntryCount()).isEqualTo(2);
    }
}
