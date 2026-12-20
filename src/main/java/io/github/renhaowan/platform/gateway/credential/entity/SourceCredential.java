package io.github.renhaowan.platform.gateway.credential.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 来源凭证（按来源 + 用途唯一）：策略类型、公开配置 JSON、敏感配置密文与凭证版本。
 * 密文用 AAD 绑定来源与用途，敏感值只入不出。
 */
@Data
@TableName("source_credential")
public class SourceCredential {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sourceKey;

    /** invoke（业务调用） | contract-fetch（契约拉取专用） */
    private String purpose;

    private String strategyType;

    /** 非敏感策略配置 JSON：如静态头的 headerName */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String publicConfig;

    /** 敏感配置（如 headerValue、登录密码）加密后的密文 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String secretCiphertext;

    /** 凭证每次变更递增，供后续内存令牌缓存失效使用 */
    private Long credentialVersion;

    private LocalDateTime updatedAt;
}
