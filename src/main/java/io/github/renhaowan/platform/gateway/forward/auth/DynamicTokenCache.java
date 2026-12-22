package io.github.renhaowan.platform.gateway.forward.auth;

import io.github.renhaowan.platform.gateway.credential.SourceCredentialChangedEvent;
import java.time.Clock;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 动态令牌内存缓存（仅共享服务账号等平台级凭证使用，不落库、不落日志）。
 * <p>
 * 缓存键为「来源 + 用途」，同一凭证的登录与 401 刷新都按该键单飞：并发请求共享同一次上游调用
 * （成功与失败都共享）；凭证变更、清空或来源禁用/下线事件会递增来源代数并移除缓存，使旧令牌立即失效。
 */
@Component
public class DynamicTokenCache {

    public record CachedToken(String accessToken, String refreshToken, long refreshAtMillis, long generation) {
    }

    public record TokenResult(boolean success, String accessToken, String refreshToken, String error) {
        public static TokenResult ok(String accessToken, String refreshToken) {
            return new TokenResult(true, accessToken, refreshToken, null);
        }

        public static TokenResult failure(String error) {
            return new TokenResult(false, null, null, error == null || error.isBlank() ? "令牌获取失败" : error);
        }
    }

    private final Clock clock;
    private final ConcurrentMap<String, CachedToken> entries = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> generations = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, CompletableFuture<TokenResult>> inFlight = new ConcurrentHashMap<>();

    public DynamicTokenCache() {
        this(Clock.systemUTC());
    }

    DynamicTokenCache(Clock clock) {
        this.clock = clock;
    }

    /** 缓存未过期且尚未进入提前刷新窗口时返回令牌，否则单飞获取新令牌。 */
    public TokenResult getOrFetch(String sourceKey, String purpose, long ttlSeconds, long refreshAheadSeconds,
                                  Supplier<TokenResult> loader) {
        return getOrFetch(sourceKey, purpose, ttlSeconds, refreshAheadSeconds, existing -> loader.get());
    }

    /**
     * 缓存未过期且尚未进入提前刷新窗口时返回令牌，否则单飞获取新令牌。
     * loader 会收到当前已过期或进入提前刷新窗口的旧条目（首次获取时为 null），
     * 供有刷新接口的策略在提前换新时使用刷新令牌，而不是无条件重新登录。
     */
    public TokenResult getOrFetch(String sourceKey, String purpose, long ttlSeconds, long refreshAheadSeconds,
                                  Function<CachedToken, TokenResult> loader) {
        String key = key(sourceKey, purpose);
        long generation = currentGeneration(sourceKey);
        CachedToken cached = validEntry(key, generation);
        if (cached != null) {
            return TokenResult.ok(cached.accessToken(), cached.refreshToken());
        }
        return singleFlight(flightKey(key, generation), () -> {
            long current = currentGeneration(sourceKey);
            CachedToken again = validEntry(key, current);
            if (again != null) {
                return TokenResult.ok(again.accessToken(), again.refreshToken());
            }
            CachedToken existing = rawEntry(key, current);
            TokenResult result = loader.apply(existing);
            if (result != null && result.success()) {
                store(key, sourceKey, result, ttlSeconds, refreshAheadSeconds, current);
            } else if (existing != null) {
                evictIfCurrent(key, current);
            }
            return result == null ? TokenResult.failure("令牌获取失败") : result;
        });
    }

    /**
     * 收到 401 后强制刷新：若并发期间已有其他请求刷新出不同于 {@code previousAccessToken} 的令牌则直接复用，
     * 否则按来源 + 用途单飞执行 {@code refresher}（入参为缓存中旧条目，可能为 null 或已过期）。
     */
    public TokenResult refresh(String sourceKey, String purpose, long ttlSeconds, long refreshAheadSeconds,
                               String previousAccessToken, Function<CachedToken, TokenResult> refresher) {
        String key = key(sourceKey, purpose);
        long generation = currentGeneration(sourceKey);
        CachedToken cached = validEntry(key, generation);
        if (cached != null && previousAccessToken != null && !cached.accessToken().equals(previousAccessToken)) {
            return TokenResult.ok(cached.accessToken(), cached.refreshToken());
        }
        return singleFlight(flightKey(key, generation), () -> {
            long current = currentGeneration(sourceKey);
            CachedToken again = validEntry(key, current);
            if (again != null && previousAccessToken != null && !again.accessToken().equals(previousAccessToken)) {
                return TokenResult.ok(again.accessToken(), again.refreshToken());
            }
            TokenResult result = refresher.apply(rawEntry(key, current));
            if (result != null && result.success()) {
                store(key, sourceKey, result, ttlSeconds, refreshAheadSeconds, current);
            } else if (result != null) {
                // 刷新失败时丢弃已失效的旧令牌，下一次请求重新走完整登录
                evictIfCurrent(key, current);
            }
            return result == null ? TokenResult.failure("令牌刷新失败") : result;
        });
    }

    private void evictIfCurrent(String key, long generation) {
        entries.computeIfPresent(key, (k, entry) -> entry.generation() == generation ? null : entry);
    }

    /** 来源凭证变更、删除、来源禁用/下线时调用：旧令牌立即失效，在途旧代数结果不再写入缓存。 */
    public void invalidateSource(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) {
            return;
        }
        generations.merge(sourceKey, 1L, Long::sum);
        String prefix = sourceKey + ":";
        entries.keySet().removeIf(key -> key.startsWith(prefix));
    }

    /** 事务内更新凭证时等提交后再失效缓存，避免回滚后误清；无事务的发布方仍走 fallback。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCredentialChanged(SourceCredentialChangedEvent event) {
        if (event != null) {
            invalidateSource(event.sourceKey());
        }
    }

    /** 测试可观察用。 */
    int cachedEntryCount() {
        return entries.size();
    }

    private void store(String key, String sourceKey, TokenResult result, long ttlSeconds,
                       long refreshAheadSeconds, long generation) {
        long now = clock.millis();
        long ttlMillis = Math.max(1L, ttlSeconds) * 1000L;
        long aheadMillis = Math.max(0L, refreshAheadSeconds) * 1000L;
        long refreshAt = now + Math.max(1L, ttlMillis - aheadMillis);
        entries.put(key, new CachedToken(result.accessToken(), result.refreshToken(), refreshAt, generation));
    }

    private CachedToken validEntry(String key, long generation) {
        CachedToken entry = rawEntry(key, generation);
        if (entry == null) {
            return null;
        }
        return clock.millis() < entry.refreshAtMillis() ? entry : null;
    }

    private CachedToken rawEntry(String key, long generation) {
        CachedToken entry = entries.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.generation() != generation) {
            entries.remove(key, entry);
            return null;
        }
        return entry;
    }

    private TokenResult singleFlight(String flightKey, Supplier<TokenResult> work) {
        CompletableFuture<TokenResult> mine = new CompletableFuture<>();
        CompletableFuture<TokenResult> existing = inFlight.putIfAbsent(flightKey, mine);
        if (existing != null) {
            return existing.join();
        }
        try {
            TokenResult result = work.get();
            mine.complete(result);
            return result;
        } catch (RuntimeException e) {
            TokenResult failure = TokenResult.failure("令牌获取失败");
            mine.complete(failure);
            return failure;
        } finally {
            inFlight.remove(flightKey, mine);
        }
    }

    private long currentGeneration(String sourceKey) {
        if (sourceKey == null) {
            return 0L;
        }
        return generations.getOrDefault(sourceKey, 0L);
    }

    private static String key(String sourceKey, String purpose) {
        String safeSource = sourceKey == null ? "" : sourceKey;
        String safePurpose = purpose == null || purpose.isBlank() ? "default" : purpose;
        return safeSource + ":" + safePurpose;
    }

    private static String flightKey(String key, long generation) {
        return key + "@" + generation;
    }
}
