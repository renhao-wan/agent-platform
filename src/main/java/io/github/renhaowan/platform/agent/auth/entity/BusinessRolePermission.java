package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 业务角色-工具权限映射（app_business_role_permission）。 */
@Data
@TableName("app_business_role_permission")
public class BusinessRolePermission {

    @TableId(type = IdType.INPUT)
    private String roleCode;

    private String permissionCode;
}
