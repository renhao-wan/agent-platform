package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 调用方（统一入口）：标识"谁在调平台"。
 * <p>
 * 管理后台、飞书机器人、第三方系统都是调用方；差异由 {@code authType} 声明的认证方式决定。
 * 使用调用方密钥的调用方只存 SHA-256 摘要，明文在创建时返回一次。
 */
@Data
@TableName("api_client")
public class ApiClient {

    public static final int STATUS_ENABLED = 1;

    @TableId(type = IdType.INPUT)
    private String clientId;

    private String name;

    /** 认证方式：account-session / feishu-event / client-secret */
    private String authType;

    /** 调用方密钥的 SHA-256 十六进制摘要；不使用调用方密钥的认证方式为 NULL */
    private String secretHash;

    /** 1 启用 0 停用 */
    private Integer enabled;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
