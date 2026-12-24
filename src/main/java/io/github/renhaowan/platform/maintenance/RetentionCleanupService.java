package io.github.renhaowan.platform.maintenance;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.entity.RbacAuditLog;
import io.github.renhaowan.platform.agent.auth.mapper.RbacAuditLogMapper;
import io.github.renhaowan.platform.agent.memory.entity.LlmUsage;
import io.github.renhaowan.platform.agent.memory.impl.ChatHistoryCleaner;
import io.github.renhaowan.platform.agent.memory.mapper.LlmUsageMapper;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenBindCode;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenOAuthState;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenBindCodeMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenOAuthStateMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 按保留期清理运行数据与审计日志。
 * <p>审计日志只按时间窗口清理，不提供逐条删除或清空全部；对话会话以最后活跃时间判断，
 * 仍有较新消息或摘要的会话不会被清理。
 */
@Slf4j
@Service
public class RetentionCleanupService {

    private final RbacAuditLogMapper auditLogMapper;
    private final ChatHistoryCleaner historyCleaner;
    private final LlmUsageMapper usageMapper;
    private final UserTokenBindCodeMapper bindCodeMapper;
    private final UserTokenOAuthStateMapper oauthStateMapper;
    private final RbacAuditService auditService;
    private final RetentionProperties properties;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    @Autowired
    public RetentionCleanupService(RbacAuditLogMapper auditLogMapper,
                                   ChatHistoryCleaner historyCleaner,
                                   LlmUsageMapper usageMapper,
                                   UserTokenBindCodeMapper bindCodeMapper,
                                   UserTokenOAuthStateMapper oauthStateMapper,
                                   RbacAuditService auditService,
                                   RetentionProperties properties,
                                   MeterRegistry meterRegistry) {
        this(auditLogMapper, historyCleaner, usageMapper, bindCodeMapper, oauthStateMapper,
                auditService, properties, meterRegistry, Clock.systemDefaultZone());
    }

    RetentionCleanupService(RbacAuditLogMapper auditLogMapper,
                            ChatHistoryCleaner historyCleaner,
                            LlmUsageMapper usageMapper,
                            UserTokenBindCodeMapper bindCodeMapper,
                            UserTokenOAuthStateMapper oauthStateMapper,
                            RbacAuditService auditService,
                            RetentionProperties properties,
                            MeterRegistry meterRegistry,
                            Clock clock) {
        this.auditLogMapper = auditLogMapper;
        this.historyCleaner = historyCleaner;
        this.usageMapper = usageMapper;
        this.bindCodeMapper = bindCodeMapper;
        this.oauthStateMapper = oauthStateMapper;
        this.auditService = auditService;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
    }

    /** 清理全部过期数据；定时任务调用，手工审计清理只清理审计日志。 */
    @Transactional
    public CleanupResult cleanupAll() {
        LocalDateTime now = LocalDateTime.now(clock);

        LocalDateTime auditCutoff = now.minusDays(properties.getAuditDays());
        int auditDeleted = deleteExpiredAudit(auditCutoff);
        recordAuditPurge(auditDeleted, auditCutoff);
        recordMetric("audit", auditDeleted);

        ChatHistoryCleaner.DeletionResult chat = historyCleaner.deleteInactiveBefore(
                now.minusDays(properties.getChatDays()));

        LocalDateTime usageCutoff = now.minusDays(properties.getUsageDays());
        int usageDeleted = usageMapper.delete(new QueryWrapper<LlmUsage>().lt("created_at", usageCutoff));

        LocalDateTime ephemeralCutoff = now.minusHours(properties.getEphemeralHours());
        int bindCodesDeleted = bindCodeMapper.delete(new QueryWrapper<UserTokenBindCode>()
                .and(w -> w.lt("expires_at", ephemeralCutoff).or().lt("used_at", ephemeralCutoff)));
        int oauthStatesDeleted = oauthStateMapper.delete(new QueryWrapper<UserTokenOAuthState>()
                .and(w -> w.lt("expires_at", ephemeralCutoff).or().lt("used_at", ephemeralCutoff)));

        recordMetric("chat-sessions", chat.sessions());
        recordMetric("chat-messages", chat.messages());
        recordMetric("checkpoints", chat.checkpoints());
        recordMetric("llm-usage", usageDeleted);
        recordMetric("bind-codes", bindCodesDeleted);
        recordMetric("oauth-states", oauthStatesDeleted);

        CleanupResult result = new CleanupResult(auditDeleted, chat.sessions(), chat.messages(),
                chat.checkpoints(), usageDeleted, bindCodesDeleted, oauthStatesDeleted);
        log.info("保留期清理完成：审计 {}，会话 {}，消息 {}，摘要 {}，用量 {}，绑定码 {}，OAuth状态 {}",
                result.auditLogs(), result.chatSessions(), result.chatMessages(), result.checkpoints(),
                result.llmUsage(), result.bindCodes(), result.oauthStates());
        return result;
    }

    /** 手工清理已过期的审计日志；清理动作本身写入审计（仅实际删除到记录时）。 */
    @Transactional
    public AuditPurgeResult purgeExpiredAudit() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime cutoff = now.minusDays(properties.getAuditDays());
        int deleted = deleteExpiredAudit(cutoff);
        recordAuditPurge(deleted, cutoff);
        recordMetric("audit", deleted);
        return new AuditPurgeResult(deleted, cutoff);
    }

    public int auditRetentionDays() {
        return properties.getAuditDays();
    }

    private int deleteExpiredAudit(LocalDateTime cutoff) {
        return auditLogMapper.delete(new QueryWrapper<RbacAuditLog>().lt("created_at", cutoff));
    }

    private void recordAuditPurge(int deleted, LocalDateTime cutoff) {
        if (deleted <= 0) {
            return;
        }
        auditService.record("audit.purge", "audit-log", "expired",
                "清理 " + cutoff.toLocalDate() + " 之前的 " + deleted + " 条过期审计日志", null);
    }

    private void recordMetric(String category, int count) {
        if (count <= 0) {
            return;
        }
        Counter.builder("platform.retention.cleaned")
                .description("按保留期清理的过期记录数")
                .tag("category", category)
                .register(meterRegistry)
                .increment(count);
    }

    public record CleanupResult(int auditLogs, int chatSessions, int chatMessages, int checkpoints,
                               int llmUsage, int bindCodes, int oauthStates) {

        public long total() {
            return (long) auditLogs + chatSessions + chatMessages + checkpoints
                    + llmUsage + bindCodes + oauthStates;
        }
    }

    public record AuditPurgeResult(int deleted, LocalDateTime cutoff) {
    }
}
