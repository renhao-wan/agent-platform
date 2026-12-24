package io.github.renhaowan.platform.agent.auth;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 两套独立授权域：平台角色（管理后台静态权限）与业务角色（工具调用权限）。
 * <p>账号共用，角色与权限集合分开加载、分开匹配；平台 {@code *} 不包含业务权限，反之亦然。
 */
public interface RbacService {

    String WILDCARD = "*";

    Optional<UserPrincipal> loadPrincipal(long uid);

    Set<String> platformRolesOfUser(long uid);

    Set<String> businessRolesOfUser(long uid);

    Set<String> platformPermissionsOfRoles(Set<String> roles);

    Set<String> businessPermissionsOfRoles(Set<String> roles);

    List<RoleView> listPlatformRoles();

    RoleView createPlatformRole(RoleCommand command);

    RoleView updatePlatformRole(String code, RoleUpdateCommand command);

    void deletePlatformRole(String code);

    void replacePlatformPermissions(String roleCode, Set<String> permissions);

    PermissionCatalogView platformPermissionCatalog();

    List<RoleView> listBusinessRoles();

    RoleView createBusinessRole(RoleCommand command);

    RoleView updateBusinessRole(String code, RoleUpdateCommand command);

    void deleteBusinessRole(String code);

    void replaceBusinessPermissions(String roleCode, Set<String> permissions);

    PermissionCatalogView businessPermissionCatalog();

    record RoleCommand(String code, String name, String description) {
    }

    record RoleUpdateCommand(String name, String description) {
    }

    record RoleView(String code, String name, String description, boolean builtin,
                    Set<String> permissions, long userCount) {
    }

    /**
     * 权限项。source：platform / contract / manual / mixed / retained / stale。
     * 业务权限的 referencedByTools 表示当前引用该权限码的在场工具数量。
     */
    record PermissionItem(String code, String name, String description, String source,
                          int referencedByTools, boolean stale) {
    }

    record PermissionGroup(String key, String title, String sourceKey, List<PermissionItem> permissions) {
    }

    record PermissionCatalogView(List<PermissionGroup> groups) {
    }
}
