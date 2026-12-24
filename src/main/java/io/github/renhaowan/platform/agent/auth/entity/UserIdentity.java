package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 入站身份联邦：外部身份（provider + external_user_id）→ 平台用户（app_user.id）。
 * <p>
 * 与出站映射 {@code user_mapping} 方向相反：这里回答"谁进来"，那里回答"以什么身份调业务系统"。
 * {@code provider=feishu} 的口径是「本平台的这个飞书应用」（open_id 是应用级的）。
 */
@Data
@TableName("user_identity")
public class UserIdentity {

    public static final String BOUND_VIA_AUTO = "auto";
    public static final String BOUND_VIA_MANUAL = "manual";
    public static final String BOUND_VIA_SELF = "self";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String provider;

    private String externalUserId;

    private Long userId;

    /** 提供方解析的可读名称快照（不是身份键）。 */
    private String displayName;

    /** 绑定方式：随账号自动创建 / 管理员绑定 / 本人自助。 */
    private String boundVia;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
