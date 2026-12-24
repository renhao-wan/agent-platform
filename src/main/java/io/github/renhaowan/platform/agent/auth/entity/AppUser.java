package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 平台用户（app_user）。平台角色见 app_user_platform_role，业务角色见 app_user_business_role；
 * 密码存 PBKDF2 摘要，历史 SHA-256 摘要仅在登录时兼容校验并原地升级。
 */
@Data
@TableName("app_user")
public class AppUser {

    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_BUSINESS_ADMIN = "BUSINESS_ADMIN";
    public static final int STATUS_ENABLED = 1;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    /** PBKDF2 摘要（pbkdf2$iter$salt$hash）；历史数据可能是 64 位 SHA-256 十六进制 */
    private String passwordHash;

    /** 1 启用 0 停用 */
    private Integer status;

    private LocalDateTime createdAt;
}
