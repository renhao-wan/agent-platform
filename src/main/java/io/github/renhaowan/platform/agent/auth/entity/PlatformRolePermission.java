package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 平台角色-平台权限映射（app_platform_role_permission）。 */
@Data
@TableName("app_platform_role_permission")
public class PlatformRolePermission {

    @TableId(type = IdType.INPUT)
    private String roleCode;

    private String permissionCode;
}
