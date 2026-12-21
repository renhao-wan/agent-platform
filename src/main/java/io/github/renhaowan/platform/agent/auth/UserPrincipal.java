package io.github.renhaowan.platform.agent.auth;

import java.util.Set;

/**
 * 已认证用户的身份与授权快照（由 RBAC 表在请求时加载，不由客户端 token 权威决定）：
 * uid = app_user.id，username = 用户名，roles = 绑定的全部角色码，
 * permissions = 这些角色的权限码并集，clientId = 调用方标识（来自 JWT cid，默认 console）。
 * <p>不可变值对象——跨线程传递（HTTP 线程 → agent-loop 线程池）安全，是权限闸门与
 * 工具过滤的唯一身份凭据。权限匹配支持 {@code *} 与 {@code 前缀:*}。
 */
public record UserPrincipal(long uid, String username, Set<String> roles,
                            Set<String> permissions, String clientId) {

    public UserPrincipal {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
        clientId = (clientId == null || clientId.isBlank()) ? ApiClientService.CONSOLE_CLIENT_ID : clientId;
    }

    public UserPrincipal(long uid, String username, Set<String> roles, Set<String> permissions) {
        this(uid, username, roles, permissions, ApiClientService.CONSOLE_CLIENT_ID);
    }

    /** 测试与守卫场景的便捷构造：把单个角色码当作角色集合，用户名用 uid 占位。 */
    public UserPrincipal(long uid, String role, Set<String> permissions) {
        this(uid, "user-" + uid,
                role == null || role.isBlank() ? Set.of() : Set.of(role),
                permissions, ApiClientService.CONSOLE_CLIENT_ID);
    }

    public UserPrincipal withClientId(String clientId) {
        return new UserPrincipal(uid, username, roles, permissions, clientId);
    }

    public boolean hasPermission(String permission) {
        return PermissionCodes.matchesAny(permissions, permission);
    }
}
