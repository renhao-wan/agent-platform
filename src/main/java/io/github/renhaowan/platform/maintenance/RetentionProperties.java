package io.github.renhaowan.platform.maintenance;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 数据保留期与清理配置（application.yml 的 platform.retention.*）。
 * <p>按类别配置保留天数：审计日志、对话会话/消息/摘要、LLM 用量；一次性绑定码与 OAuth 状态按小时保留。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "platform.retention")
public class RetentionProperties {

    /** 是否启用定时清理任务；关闭后仍可手工触发审计日志清理。 */
    private boolean enabled = true;

    /** 每日清理任务 cron（Spring 6 字段表达式）。 */
    @NotBlank
    private String cron = "0 30 3 * * *";

    /** 审计日志保留天数（早于该时间的记录会被清理）。 */
    @Min(1)
    private int auditDays = 180;

    /** 对话会话、消息与上下文摘要保留天数（按会话最后活跃时间判断）。 */
    @Min(1)
    private int chatDays = 180;

    /** LLM 原始用量记录保留天数。 */
    @Min(1)
    private int usageDays = 180;

    /** 过期绑定码与 OAuth 授权状态在过期/消费后额外保留的小时数。 */
    @Min(1)
    private int ephemeralHours = 24;
}
