package io.github.renhaowan.platform.gateway.usertoken.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** 飞书一次性绑定链接：只存随机码的 SHA-256 摘要，不存原文。 */
@Data
@TableName("user_token_bind_code")
public class UserTokenBindCode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String codeHash;

    private String sourceKey;

    private Long userId;

    private LocalDateTime expiresAt;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime usedAt;

    private LocalDateTime createdAt;
}
