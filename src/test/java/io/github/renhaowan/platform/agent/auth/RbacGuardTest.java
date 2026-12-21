package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.entity.AppRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RbacGuardTest {

    @Mock
    private AppUserMapper userMapper;
    @Mock
    private AppUserRoleMapper userRoleMapper;
    @Mock
    private AppRolePermissionMapper rolePermissionMapper;

    private RbacGuard guard() {
        return new RbacGuard(userMapper, userRoleMapper, rolePermissionMapper);
    }

    private static AppUser user(long id) {
        AppUser user = new AppUser();
        user.setId(id);
        user.setStatus(AppUser.STATUS_ENABLED);
        return user;
    }

    private static AppUserRole binding(long userId, String role) {
        AppUserRole row = new AppUserRole();
        row.setUserId(userId);
        row.setRoleCode(role);
        return row;
    }

    private static AppRolePermission permission(String role, String code) {
        AppRolePermission row = new AppRolePermission();
        row.setRoleCode(role);
        row.setPermissionCode(code);
        return row;
    }

    @Test
    void disablingLastCustomRoleRbacManagerIsRejected() {
        // 没有任何 ADMIN 角色，但 CUSTOM 角色拥有 admin:rbac——保护必须按权限而不是角色名
        when(userMapper.selectList(any())).thenReturn(List.of(user(1L), user(2L)));
        when(userRoleMapper.selectList(isNull())).thenReturn(List.of(binding(1L, "CUSTOM"), binding(2L, "STAFF")));
        when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(permission("CUSTOM", "admin:rbac")));

        assertThatThrownBy(() -> guard().assertDisableKeepsManager(1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("admin:rbac");
    }

    @Test
    void disablingOneOfTwoManagersPasses() {
        when(userMapper.selectList(any())).thenReturn(List.of(user(1L), user(2L)));
        when(userRoleMapper.selectList(isNull())).thenReturn(List.of(binding(1L, "ADMIN"), binding(2L, "ADMIN")));
        when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(permission("ADMIN", "*")));

        assertThatCode(() -> guard().assertDisableKeepsManager(1L)).doesNotThrowAnyException();
    }

    @Test
    void wildcardAndPrefixWildcardCountAsRbacManager() {
        for (String granted : Set.of("*", "admin:*", "admin:rbac")) {
            when(userMapper.selectList(any())).thenReturn(List.of(user(1L), user(2L)));
            when(userRoleMapper.selectList(isNull()))
                    .thenReturn(List.of(binding(1L, "OPS"), binding(2L, "OPS")));
            when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(permission("OPS", granted)));

            assertThatCode(() -> guard().assertDisableKeepsManager(1L)).as("granted=%s", granted)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void changingLastManagerRolesIsRejectedButNonLastPasses() {
        when(userMapper.selectList(any())).thenReturn(List.of(user(1L), user(2L)));
        when(userRoleMapper.selectList(isNull())).thenReturn(List.of(binding(1L, "CUSTOM")));
        when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(permission("CUSTOM", "admin:rbac")));

        assertThatThrownBy(() -> guard().assertRolesChangeKeepsManager(1L, Set.of("STAFF")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> guard().assertRolesChangeKeepsManager(2L, Set.of("STAFF")))
                .doesNotThrowAnyException();
        assertThatCode(() -> guard().assertRolesChangeKeepsManager(1L, Set.of("CUSTOM", "STAFF")))
                .doesNotThrowAnyException();
    }
}
