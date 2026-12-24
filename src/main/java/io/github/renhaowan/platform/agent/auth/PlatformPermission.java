package io.github.renhaowan.platform.agent.auth;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** 平台管理权限集中登记（业务权限来自工具契约与工具治理配置，不在此列）。 */
public enum PlatformPermission {

    ADMIN_USERS("admin:users", "用户管理", "创建/停用用户、分配角色"),
    ADMIN_RBAC("admin:rbac", "平台角色与权限", "新建/编辑/删除平台角色、配置平台角色权限"),
    ADMIN_AUDIT("admin:audit", "审计日志", "查看角色与权限变更记录"),
    ADMIN_SOURCES("admin:sources", "契约来源与连接凭证", "管理业务系统来源、连接方式与凭证、触发对账"),
    ADMIN_TOOLS("admin:tools", "工具目录与治理", "启用/停用工具、覆盖权限要求与人工确认"),
    ADMIN_TOOL_PERMISSIONS("admin:tool-permissions", "业务角色与工具权限", "新建/编辑/删除业务角色、配置业务角色工具权限"),
    ADMIN_MAPPINGS("admin:mappings", "业务系统映射", "维护平台用户到业务系统账号的映射"),
    ADMIN_IDENTITIES("admin:identities", "入站身份绑定", "维护外部身份与平台用户的绑定"),
    ADMIN_USER_TOKENS("admin:user-tokens", "个人令牌管理", "查看个人令牌绑定状态、撤销绑定"),
    ADMIN_CLIENTS("admin:clients", "调用方管理", "管理调用方凭证、按调用方查看会话与用量"),
    ADMIN_MODELS("admin:models", "模型配置", "维护对话模型接口地址、模型名与密钥");

    private final String code;
    private final String label;
    private final String description;

    PlatformPermission(String code, String label, String description) {
        this.code = code;
        this.label = label;
        this.description = description;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }

    public static Optional<PlatformPermission> of(String code) {
        return Arrays.stream(values()).filter(p -> p.code.equals(code)).findFirst();
    }

    public static Set<String> codes() {
        return Arrays.stream(values()).map(PlatformPermission::code)
                .collect(Collectors.toUnmodifiableSet());
    }
}
