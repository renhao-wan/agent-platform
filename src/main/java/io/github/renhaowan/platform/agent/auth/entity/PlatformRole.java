package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** 平台角色（管理后台 RBAC）：只承载 PlatformPermission。 */
@Data
@TableName("app_platform_role")
public class PlatformRole {

    @TableId(type = IdType.INPUT)
    private String code;

    private String name;

    private String description;

    /** 1 = 内置角色（不可改名称/描述/删除） */
    private Integer builtin;

    /** 1 = 默认权限已经初始化过；管理员后续的编辑不重置 */
    private Integer seeded;

    private LocalDateTime createdAt;
}
