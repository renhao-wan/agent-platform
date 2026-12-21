package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** RBAC 审计日志（rbac_audit_log）。 */
@Data
@TableName("rbac_audit_log")
public class RbacAuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long actorUid;

    private String actorUsername;

    private String action;

    private String targetType;

    private String targetId;

    private String summary;

    private String detail;

    private LocalDateTime createdAt;
}
