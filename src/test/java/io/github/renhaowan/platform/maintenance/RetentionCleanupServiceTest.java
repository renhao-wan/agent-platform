package io.github.renhaowan.platform.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.mapper.RbacAuditLogMapper;
import io.github.renhaowan.platform.agent.memory.impl.ChatHistoryCleaner;
import io.github.renhaowan.platform.agent.memory.mapper.LlmUsageMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenBindCodeMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenOAuthStateMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RetentionCleanupServiceTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-06-01T00:00:00Z"), ZoneOffset.UTC);

    @Mock
    private RbacAuditLogMapper auditLogMapper;
    @Mock
    private ChatHistoryCleaner historyCleaner;
    @Mock
    private LlmUsageMapper usageMapper;
    @Mock
    private UserTokenBindCodeMapper bindCodeMapper;
    @Mock
    private UserTokenOAuthStateMapper oauthStateMapper;
    @Mock
    private RbacAuditService auditService;

    private final RetentionProperties properties = new RetentionProperties();
    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private RetentionCleanupService service;

    @BeforeEach
    void setUp() {
        service = new RetentionCleanupService(auditLogMapper, historyCleaner, usageMapper,
                bindCodeMapper, oauthStateMapper, auditService, properties, meterRegistry, FIXED_CLOCK);
    }

    @Test
    void cleanupAllPurgesExpiredDataAndKeepsSessionsWithRecentActivity() {
        when(auditLogMapper.delete(any())).thenReturn(7);
        when(historyCleaner.deleteInactiveBefore(any()))
                .thenReturn(new ChatHistoryCleaner.DeletionResult(1, 10, 2));
        when(usageMapper.delete(any())).thenReturn(5);
        when(bindCodeMapper.delete(any())).thenReturn(4);
        when(oauthStateMapper.delete(any())).thenReturn(3);

        RetentionCleanupService.CleanupResult result = service.cleanupAll();

        assertThat(result.auditLogs()).isEqualTo(7);
        assertThat(result.chatSessions()).isEqualTo(1);
        assertThat(result.chatMessages()).isEqualTo(10);
        assertThat(result.checkpoints()).isEqualTo(2);
        assertThat(result.llmUsage()).isEqualTo(5);
        assertThat(result.bindCodes()).isEqualTo(4);
        assertThat(result.oauthStates()).isEqualTo(3);
        assertThat(result.total()).isEqualTo(32);
        verify(historyCleaner).deleteInactiveBefore(
                LocalDateTime.of(2026, 6, 1, 0, 0).minusDays(180));
        verify(auditService).record(eq("audit.purge"), eq("audit-log"), eq("expired"),
                contains("7 条"), isNull());
        assertThat(meterRegistry.get("platform.retention.cleaned")
                .tag("category", "audit").counter().count()).isEqualTo(7);
        assertThat(meterRegistry.get("platform.retention.cleaned")
                .tag("category", "chat-messages").counter().count()).isEqualTo(10);
    }

    @Test
    void purgeExpiredAuditReturnsDeletedCountAndCutoff() {
        when(auditLogMapper.delete(any())).thenReturn(12);

        RetentionCleanupService.AuditPurgeResult result = service.purgeExpiredAudit();

        assertThat(result.deleted()).isEqualTo(12);
        assertThat(result.cutoff())
                .isEqualTo(LocalDateTime.of(2026, 6, 1, 0, 0).minusDays(180));
        verify(auditService).record(eq("audit.purge"), eq("audit-log"), eq("expired"),
                contains("12 条"), isNull());
    }

    @Test
    void purgeExpiredAuditDoesNotRecordAuditWhenNothingDeleted() {
        when(auditLogMapper.delete(any())).thenReturn(0);

        RetentionCleanupService.AuditPurgeResult result = service.purgeExpiredAudit();

        assertThat(result.deleted()).isZero();
        verify(auditService, never()).record(any(), any(), any(), any(), any());
        assertThat(meterRegistry.find("platform.retention.cleaned").counters()).isEmpty();
    }

    @Test
    void expiredSessionsOnlyAreDeletedWhenNoRecentActivity() {
        when(historyCleaner.deleteInactiveBefore(any()))
                .thenReturn(new ChatHistoryCleaner.DeletionResult(1, 2, 1));
        when(auditLogMapper.delete(any())).thenReturn(0);
        when(usageMapper.delete(any())).thenReturn(0);
        when(bindCodeMapper.delete(any())).thenReturn(0);
        when(oauthStateMapper.delete(any())).thenReturn(0);

        RetentionCleanupService.CleanupResult result = service.cleanupAll();

        assertThat(result.chatSessions()).isEqualTo(1);
        verify(historyCleaner).deleteInactiveBefore(
                LocalDateTime.of(2026, 6, 1, 0, 0).minusDays(180));
    }
}
