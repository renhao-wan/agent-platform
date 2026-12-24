package io.github.renhaowan.platform.maintenance;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每日按保留期清理过期数据；关闭方式：platform.retention.enabled=false。
 * 清理失败只记录日志，由下一次定时任务重试，不影响平台其他功能。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "platform.retention", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class RetentionCleanupScheduler {

    private final RetentionCleanupService cleanupService;

    public RetentionCleanupScheduler(RetentionCleanupService cleanupService) {
        this.cleanupService = cleanupService;
    }

    @Scheduled(cron = "${platform.retention.cron:0 30 3 * * *}")
    public void cleanup() {
        try {
            cleanupService.cleanupAll();
        } catch (Exception e) {
            log.error("保留期清理任务失败", e);
        }
    }
}
