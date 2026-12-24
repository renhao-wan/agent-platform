package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 用户-业务角色绑定（app_user_business_role，复合主键 user_id + role_code）。 */
@Data
@TableName("app_user_business_role")
public class UserBusinessRole {

    @TableId(type = IdType.INPUT)
    private Long userId;

    private String roleCode;
}
