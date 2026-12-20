package io.github.renhaowan.platform.gateway.mapping;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 出站映射：平台用户 → 某业务系统的用户号（命名口径见决策 11）。
 * <p>
 * 与入站身份 {@code user_identity}（谁进来）方向相反：这里决定"以谁的名义调业务系统"。
 * 外部用户号用字符串：真实后台常见工号、手机号等，不假设是数字 id。
 */
@Data
@TableName("user_mapping")
public class UserMapping {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sourceKey;

    /** 平台用户 id（app_user.id） */
    private Long userId;

    /** 业务系统自己的用户号 */
    private String externalUserId;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
