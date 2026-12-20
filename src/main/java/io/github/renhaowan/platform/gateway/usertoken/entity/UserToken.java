package io.github.renhaowan.platform.gateway.usertoken.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 每用户令牌：来源 + 平台用户唯一。令牌与刷新令牌分别加密存储，只入不出；
 * 状态为 ACTIVE / INVALID（失效原因记录在 status_reason）。
 */
@Data
@TableName("user_token")
public class UserToken {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_INVALID = "INVALID";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sourceKey;

    private Long userId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String tokenCiphertext;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String refreshTokenCiphertext;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String backendUsername;

    private String status;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String statusReason;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime verifiedAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
