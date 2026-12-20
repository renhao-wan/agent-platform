package io.github.renhaowan.platform.gateway.usertoken.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** OAuth 授权码流程的一次性 state：只存随机 state 的 SHA-256 摘要，回调校验并消费。 */
@Data
@TableName("user_token_oauth_state")
public class UserTokenOAuthState {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String stateHash;

    private Long bindCodeId;

    private String sourceKey;

    private Long userId;

    private LocalDateTime expiresAt;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime usedAt;

    private LocalDateTime createdAt;
}
