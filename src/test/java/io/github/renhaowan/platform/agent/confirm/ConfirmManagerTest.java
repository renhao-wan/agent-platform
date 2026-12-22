package io.github.renhaowan.platform.agent.confirm;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.renhaowan.platform.agent.confirm.impl.ConfirmManagerImpl;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ConfirmManagerTest {

    private final ConfirmManager manager = new ConfirmManagerImpl();

    @Test
    void approvalResumesAwait() throws Exception {
        String token = manager.request("s1", 7L, "cancel_booking", "{\"id\":1}");
        CompletableFuture.runAsync(() -> {
            try {
                Thread.sleep(100);
                manager.complete(token, true);
            } catch (InterruptedException ignored) {
            }
        });

        assertThat(manager.await(token, 5)).isTrue();
        assertThat(manager.pendingOf(token)).isNull();
    }

    @Test
    void pendingCallCarriesInitiatorForOwnershipCheck() {
        String token = manager.request("s1", 7L, "cancel_booking", "{\"id\":1}");

        assertThat(manager.pendingOf(token).userId()).isEqualTo(7L);
        assertThat(manager.pendingOf(token).sessionKey()).isEqualTo("s1");
    }

    @Test
    void rejectionResumesAwaitWithFalse() throws Exception {
        String token = manager.request("s1", 7L, "cancel_booking", "{}");
        CompletableFuture.runAsync(() -> manager.complete(token, false));

        assertThat(manager.await(token, 5)).isFalse();
    }

    @Test
    void timeoutTreatedAsRejected() {
        String token = manager.request("s1", 7L, "cancel_booking", "{}");

        assertThat(manager.await(token, 0)).isFalse();
        assertThat(manager.pendingOf(token)).isNull();
    }

    @Test
    void completeUnknownTokenReturnsFalse() {
        assertThat(manager.complete("no-such-token", true)).isFalse();
    }

    @Test
    void closedConnectionCancelsAwaitAndClearsPending() {
        String token = manager.request("s1", 7L, "cancel_booking", "{}");

        long startedAt = System.nanoTime();
        assertThat(manager.await(token, 10, () -> true)).isFalse();
        long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

        assertThat(elapsedMs).isLessThan(2000L);
        assertThat(manager.pendingOf(token)).isNull();
    }

    @Test
    void connectionClosedWhileWaitingWakesAwaiterBeforeTimeout() throws Exception {
        String token = manager.request("s1", 7L, "cancel_booking", "{}");
        java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean(false);
        CompletableFuture.runAsync(() -> {
            try {
                Thread.sleep(100);
                closed.set(true);
            } catch (InterruptedException ignored) {
            }
        });

        long startedAt = System.nanoTime();
        assertThat(manager.await(token, 10, closed::get)).isFalse();
        long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

        assertThat(elapsedMs).isLessThan(2000L);
        assertThat(manager.pendingOf(token)).isNull();
    }
}
