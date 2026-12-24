package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** 入站身份自助绑定一次性码：只存随机码的 SHA-256 摘要，不存原文。 */
@Data
@TableName("identity_bind_code")
public class IdentityBindCode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String codeHash;

    private String provider;

    private String externalUserId;

    private LocalDateTime createdAt;

    private LocalDateTime expiresAt;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime usedAt;
}
