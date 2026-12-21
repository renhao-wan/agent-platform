package io.github.renhaowan.platform.agent.auth;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.entity.AppRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * "至少保留一个启用且能管理 RBAC 的用户"保护（按权限判定，不绑定角色名）。
 * 在停用用户、变更用户角色的变更前调用，模拟变更后的全量启用用户角色分配并校验。
 */
@Component
@RequiredArgsConstructor
public class RbacGuard {

    private final AppUserMapper userMapper;
    private final AppUserRoleMapper userRoleMapper;
    private final AppRolePermissionMapper rolePermissionMapper;

    public void assertDisableKeepsManager(long userId) {
        Map<Long, Set<String>> roles = enabledUserRoles();
        roles.remove(userId);
        assertManagerRemains(roles);
    }

    public void assertRolesChangeKeepsManager(long userId, Set<String> newRoles) {
        Map<Long, Set<String>> roles = enabledUserRoles();
        if (roles.containsKey(userId)) {
            roles.put(userId, newRoles == null ? Set.of() : new LinkedHashSet<>(newRoles));
        }
        assertManagerRemains(roles);
    }

    private void assertManagerRemains(Map<Long, Set<String>> userRoles) {
        Map<String, Set<String>> permissionsByRole = permissionsByRole();
        for (Set<String> roles : userRoles.values()) {
            for (String role : roles) {
                if (PermissionCodes.matchesAny(
                        permissionsByRole.getOrDefault(role, Set.of()),
                        PlatformPermission.ADMIN_RBAC.code())) {
                    return;
                }
            }
        }
        throw new IllegalArgumentException(
                "至少保留一个启用的用户拥有 " + PlatformPermission.ADMIN_RBAC.code() + " 权限");
    }

    private Map<Long, Set<String>> enabledUserRoles() {
        Set<Long> enabled = new LinkedHashSet<>();
        for (AppUser user : userMapper.selectList(
                new QueryWrapper<AppUser>().eq("status", AppUser.STATUS_ENABLED))) {
            enabled.add(user.getId());
        }
        Map<Long, Set<String>> result = new LinkedHashMap<>();
        for (AppUserRole row : userRoleMapper.selectList(null)) {
            if (row.getUserId() != null && enabled.contains(row.getUserId()) && row.getRoleCode() != null) {
                result.computeIfAbsent(row.getUserId(), k -> new LinkedHashSet<>()).add(row.getRoleCode());
            }
        }
        return result;
    }

    private Map<String, Set<String>> permissionsByRole() {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        for (AppRolePermission row : rolePermissionMapper.selectList(null)) {
            if (row.getRoleCode() != null && row.getPermissionCode() != null) {
                result.computeIfAbsent(row.getRoleCode(), k -> new LinkedHashSet<>())
                        .add(row.getPermissionCode());
            }
        }
        return result;
    }
}
