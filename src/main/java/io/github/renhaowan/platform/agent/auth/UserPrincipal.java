package io.github.renhaowan.platform.agent.auth;

import java.util.Set;

/**
 * 已认证用户的身份与授权快照（由 RBAC 表在请求时加载，不由客户端 token 权威决定）：
 * uid = app_user.id，platformRoles/platformPermissions 供管理端鉴权，
 * businessRoles/businessPermissions 供工具执行点闸门 2 鉴权；两份权限互不串用。
 * <p>不可变值对象——跨线程传递（HTTP 线程 → agent-loop 线程池）安全。
 */
public record UserPrincipal(long uid, String username,
                            Set<String> platformRoles, Set<String> businessRoles,
                            Set<String> platformPermissions, Set<String> businessPermissions,
                            String clientId) {

    public UserPrincipal {
        platformRoles = platformRoles == null ? Set.of() : Set.copyOf(platformRoles);
        businessRoles = businessRoles == null ? Set.of() : Set.copyOf(businessRoles);
        platformPermissions = platformPermissions == null ? Set.of() : Set.copyOf(platformPermissions);
        businessPermissions = businessPermissions == null ? Set.of() : Set.copyOf(businessPermissions);
        clientId = (clientId == null || clientId.isBlank()) ? ApiClientService.CONSOLE_CLIENT_ID : clientId;
    }

    public UserPrincipal(long uid, String username,
                         Set<String> platformRoles, Set<String> businessRoles,
                         Set<String> platformPermissions, Set<String> businessPermissions) {
        this(uid, username, platformRoles, businessRoles, platformPermissions, businessPermissions,
                ApiClientService.CONSOLE_CLIENT_ID);
    }

    public static UserPrincipal platformOnly(long uid, String username,
                                             Set<String> platformRoles, Set<String> platformPermissions) {
        return new UserPrincipal(uid, username, platformRoles, Set.of(), platformPermissions, Set.of());
    }

    public static UserPrincipal businessOnly(long uid, String username,
                                             Set<String> businessRoles, Set<String> businessPermissions) {
        return new UserPrincipal(uid, username, Set.of(), businessRoles, Set.of(), businessPermissions);
    }

    public UserPrincipal withClientId(String clientId) {
        return new UserPrincipal(uid, username, platformRoles, businessRoles,
                platformPermissions, businessPermissions, clientId);
    }

    public boolean hasPlatformPermission(String permission) {
        return PermissionCodes.matchesAny(platformPermissions, permission);
    }

    public boolean hasBusinessPermission(String permission) {
        return PermissionCodes.matchesAny(businessPermissions, permission);
    }
}
