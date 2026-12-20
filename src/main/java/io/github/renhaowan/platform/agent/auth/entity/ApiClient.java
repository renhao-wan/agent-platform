package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 调用方（API 客户端 / 入口）：标识"哪个入口在调平台"。
 * <p>
 * {@code console} 是控制台入口的默认调用方；外部调用方（如飞书适配器）持 clientId + secret
 * 换取平台 JWT。凭证只存 SHA-256 摘要，明文在创建时返回一次。
 */
@Data
@TableName("api_client")
public class ApiClient {

    public static final int STATUS_ENABLED = 1;

    @TableId(type = IdType.INPUT)
    private String clientId;

    private String name;

    /** 客户端密钥的 SHA-256 十六进制摘要；NULL 表示该调用方不使用凭证（如 console 走账号登录） */
    private String secretHash;

    /** 1 启用 0 停用 */
    private Integer enabled;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
