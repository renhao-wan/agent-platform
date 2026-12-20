package io.github.renhaowan.platform.gateway.credential.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 来源连接配置（与来源一一对应）：声明后台支持哪种出站用户身份、代表用户头名、
 * 契约拉取认证方式。凭证本体单独存在 source_credential 中并加密。
 */
@Data
@TableName("source_connection")
public class SourceConnection {

    @TableId(type = IdType.INPUT)
    private String sourceKey;

    /** delegation-header | shared-service-account | per-user-token */
    private String identityMode;

    /** 代表用户头名；仅 delegation-header 模式使用 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String onBehalfHeaderName;

    /** none | reuse | dedicated */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String contractFetchMode;

    /** 每用户令牌注入的请求头名，默认 Authorization */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String userTokenHeaderName;

    /** 每用户令牌前缀，默认 "Bearer "；空字符串表示发送原始令牌 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String userTokenPrefix;

    /** 绑定时校验个人令牌并读取后台用户名的地址（GET） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String userTokenVerifyUrl;

    /** 校验响应中后台用户名的 JSON 位置（如 data.username） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String userTokenUsernameJsonPath;

    private LocalDateTime updatedAt;

    public static SourceConnection defaultFor(String sourceKey) {
        SourceConnection connection = new SourceConnection();
        connection.setSourceKey(sourceKey);
        connection.setIdentityMode(SourceConnectionService.IDENTITY_DELEGATION_HEADER);
        connection.setOnBehalfHeaderName(SourceConnectionService.DEFAULT_ON_BEHALF_HEADER);
        connection.setContractFetchMode(SourceConnectionService.FETCH_NONE);
        connection.setUserTokenHeaderName(SourceConnectionService.DEFAULT_USER_TOKEN_HEADER);
        connection.setUserTokenPrefix(SourceConnectionService.DEFAULT_USER_TOKEN_PREFIX);
        connection.setUpdatedAt(LocalDateTime.now());
        return connection;
    }
}
