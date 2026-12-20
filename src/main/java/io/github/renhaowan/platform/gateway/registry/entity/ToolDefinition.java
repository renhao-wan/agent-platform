package io.github.renhaowan.platform.gateway.registry.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategy;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 工具定义（一条 = 一个可被模型调用的业务接口，来源 OpenAPI 导入）。
 * <p>
 * 可空字段一律标 {@code updateStrategy = ALWAYS}：这些列全由导入结果决定，
 * 而 MyBatis-Plus 默认跳过 null 字段，会让"业务系统删掉的声明"永远留在库里——
 * 例如接口不再要求 ADMIN 后重新导入，旧值不覆盖就等于声明改不动。
 * <p>
 * <b>不要用只含少数字段的临时实体调用 {@code updateById}：</b>ALWAYS 会把未赋值的
 * 声明列一并写成 NULL。局部更新要么先 {@code selectById} 回写整行，要么显式指定列。
 */
@Data
@TableName("tool_definition")
public class ToolDefinition {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String gatewayId;

    private String name;

    /** 契约来源标识；工具只能由来源对账写入，因此非空 */
    private String sourceKey;

    /** 契约字段的指纹：同值表示这次同步无需重写该行 */
    private String contractHash;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String description;

    private String httpMethod;

    private String urlTemplate;

    /** 工具参数 schema（JSON 字符串，OpenAPI 导入产物） */
    private String inputSchema;

    /** 契约同步写入的权限声明（可选，来自 x-required-permission） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String contractRequiredPermission;

    /** 契约同步写入的确认声明（可选，来自契约扩展或平台安全默认） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer contractRequireConfirm;

    /**
     * 权限闸门的管理员治理值：permissionOverridden=1 时生效；否则沿用契约声明。
     * effectiveRequiredPermission() 统一给出最终值。
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String requiredPermission;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer requireConfirm;

    /** 管理员显式设置权限要求后置 1，契约同步永远不碰这两列 */
    private Integer permissionOverridden;

    private Integer confirmOverridden;

    private Integer enabled;

    /** 契约中是否仍声明该工具：同步负责置 0/1，人工治理字段与它互不覆盖 */
    private Integer present;

    /** 鉴权策略类型，由来源配置在导入时复制；默认静态服务凭证头 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String authType = AuthStrategy.DEFAULT_TYPE;

    /** 转发时附带的服务凭证 header 名（如 X-Service-Key），导入时配置 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String authHeaderName;

    /** 转发时附带的服务凭证 header 值 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String authHeaderValue;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    /** 生效的权限要求：管理员显式设置优先，否则取契约声明；NULL/空表示全员可用。 */
    public String effectiveRequiredPermission() {
        if (permissionOverridden != null && permissionOverridden == 1) {
            return blankToNull(requiredPermission);
        }
        return blankToNull(contractRequiredPermission);
    }

    /** 生效的确认要求：管理员显式设置优先，否则取契约声明。 */
    public boolean effectiveRequireConfirm() {
        if (confirmOverridden != null && confirmOverridden == 1) {
            return requireConfirm != null && requireConfirm == 1;
        }
        return contractRequireConfirm != null && contractRequireConfirm == 1;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
