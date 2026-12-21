package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 用户-角色绑定（app_user_role，复合主键 user_id + role_code）。 */
@Data
@TableName("app_user_role")
public class AppUserRole {

    @TableId(type = IdType.INPUT)
    private Long userId;

    private String roleCode;
}
