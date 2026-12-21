package io.github.renhaowan.platform.agent.auth;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * RBAC：用户多角色（app_user_role）+ 角色-权限映射（app_role_permission）。
 * <p>JWT 只证明身份（uid），角色与权限每次请求从库加载——停用、降权在下一个请求生效。
 * 权限码由平台内置（{@link PlatformPermission}）与业务契约/工具治理声明共同构成，
 * 平台只存储与比对，不解释业务语义。
 */
public interface RbacService {

    String WILDCARD = "*";

    Optional<UserPrincipal> loadPrincipal(long uid);

    Set<String> rolesOfUser(long uid);

    Set<String> permissionsOfRole(String role);

    Set<String> permissionsOfRoles(Set<String> roles);

    List<RoleView> listRoles();

    RoleView createRole(RoleCommand command);

    RoleView updateRole(String code, RoleUpdateCommand command);

    void deleteRole(String code);

    /**
     * 覆盖式更新某角色的权限集合；权限码须符合 {@link PermissionCodes} 格式。
     *
     * @throws IllegalArgumentException 角色不存在或权限码非法
     */
    void replacePermissions(String roleCode, Set<String> permissions);

    /** 权限目录：平台管理 / 各业务来源 / 已失效 三组只读聚合。 */
    PermissionCatalogView permissionCatalog();

    record RoleCommand(String code, String name, String description) {
    }

    record RoleUpdateCommand(String name, String description) {
    }

    record RoleView(String code, String name, String description, boolean builtin,
                    Set<String> permissions, long userCount) {
    }

    record PermissionItem(String code, String name, String description, String source,
                          int referencedByTools, boolean stale) {
    }

    record PermissionGroup(String key, String title, String sourceKey, List<PermissionItem> permissions) {
    }

    record PermissionCatalogView(List<PermissionGroup> groups) {
    }
}
