package io.github.renhaowan.platform.agent.auth;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.PlatformRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.UserPlatformRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.PlatformRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserPlatformRoleMapper;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * "至少保留一个启用且能管理平台 RBAC 的用户"保护（只按平台角色权限判定）。
 * 业务角色与业务权限不参与该判断。
 */
@Component
@RequiredArgsConstructor
public class RbacGuard {

    private final AppUserMapper userMapper;
    private final UserPlatformRoleMapper userPlatformRoleMapper;
    private final PlatformRolePermissionMapper platformRolePermissionMapper;

    public void assertDisableKeepsManager(long userId) {
        Map<Long, Set<String>> roles = enabledUserPlatformRoles();
        roles.remove(userId);
        assertManagerRemains(roles);
    }

    public void assertRolesChangeKeepsManager(long userId, Set<String> newPlatformRoles) {
        Map<Long, Set<String>> roles = enabledUserPlatformRoles();
        if (roles.containsKey(userId)) {
            roles.put(userId, newPlatformRoles == null ? Set.of() : new LinkedHashSet<>(newPlatformRoles));
        }
        assertManagerRemains(roles);
    }

    private void assertManagerRemains(Map<Long, Set<String>> userRoles) {
        Map<String, Set<String>> permissionsByRole = platformPermissionsByRole();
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

    private Map<Long, Set<String>> enabledUserPlatformRoles() {
        Set<Long> enabled = new LinkedHashSet<>();
        for (AppUser user : userMapper.selectList(
                new QueryWrapper<AppUser>().eq("status", AppUser.STATUS_ENABLED))) {
            enabled.add(user.getId());
        }
        Map<Long, Set<String>> result = new LinkedHashMap<>();
        for (UserPlatformRole row : userPlatformRoleMapper.selectList(null)) {
            if (row.getUserId() != null && enabled.contains(row.getUserId()) && row.getRoleCode() != null) {
                result.computeIfAbsent(row.getUserId(), k -> new LinkedHashSet<>()).add(row.getRoleCode());
            }
        }
        return result;
    }

    private Map<String, Set<String>> platformPermissionsByRole() {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        for (PlatformRolePermission row : platformRolePermissionMapper.selectList(null)) {
            if (row.getRoleCode() != null && row.getPermissionCode() != null) {
                result.computeIfAbsent(row.getRoleCode(), k -> new LinkedHashSet<>())
                        .add(row.getPermissionCode());
            }
        }
        return result;
    }
}
