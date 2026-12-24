package io.github.renhaowan.platform.agent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** 业务角色：只承载工具调用权限码（随工具契约与治理配置动态变化）。 */
@Data
@TableName("app_business_role")
public class BusinessRole {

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
