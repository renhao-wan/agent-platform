package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.AppUserAdminService;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.RbacGuard;
import io.github.renhaowan.platform.agent.auth.UserIdentityService;
import io.github.renhaowan.platform.agent.auth.entity.AppRole;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AppUserAdminServiceImplTest {

    @Mock
    private AppUserMapper userMapper;
    @Mock
    private AppRoleMapper roleMapper;
    @Mock
    private AppUserRoleMapper userRoleMapper;
    @Mock
    private UserIdentityService userIdentityService;
    @Mock
    private RbacGuard rbacGuard;
    @Mock
    private RbacAuditService auditService;

    private AppUserAdminServiceImpl service() {
        return new AppUserAdminServiceImpl(userMapper, roleMapper, userRoleMapper, userIdentityService, rbacGuard, auditService);
    }

    private static AppRole role(String code, String name) {
        AppRole role = new AppRole();
        role.setCode(code);
        role.setName(name);
        return role;
    }

    private static AppUser user(long id, String username, int status) {
        AppUser user = new AppUser();
        user.setId(id);
        user.setUsername(username);
        user.setStatus(status);
        user.setCreatedAt(LocalDateTime.now());
        return user;
    }

    private static AppUserRole binding(long userId, String roleCode) {
        AppUserRole row = new AppUserRole();
        row.setUserId(userId);
        row.setRoleCode(roleCode);
        return row;
    }

    @Test
    void createValidatesUsernameAndHashesPasswordAndBindsEveryRole() {
        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", "员工"));
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", "审核员"));
        when(userMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);
        when(roleMapper.selectList(any())).thenReturn(List.of(role("STAFF", "员工"), role("reviewer", "审核员")));
        doAnswer(invocation -> {
            ((AppUser) invocation.getArgument(0)).setId(99L);
            return 1;
        }).when(userMapper).insert(any(AppUser.class));

        AppUserAdminService.UserView view = service().create(
                new AppUserAdminService.CreateCommand("newbie", "password123", Set.of("STAFF", "reviewer")));

        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(userMapper).insert(captor.capture());
        assertThat(PasswordHasher.matches("password123", captor.getValue().getPasswordHash())).isTrue();
        verify(userIdentityService).provisionForNewPlatformUser(99L, "newbie");
        ArgumentCaptor<AppUserRole> bindings = ArgumentCaptor.forClass(AppUserRole.class);
        verify(userRoleMapper, org.mockito.Mockito.times(2)).insert(bindings.capture());
        assertThat(bindings.getAllValues()).extracting(AppUserRole::getRoleCode)
                .containsExactlyInAnyOrder("STAFF", "reviewer");
        assertThat(view.roles()).containsExactlyInAnyOrder("STAFF", "reviewer");
        assertThat(view.roleNames()).containsExactlyInAnyOrder("员工", "审核员");
        assertThat(view.enabled()).isTrue();
        verify(auditService).record(eq("user.create"), eq("user"), any(), any(), eq(null));
    }

    @Test
    void createRejectsMissingRoleAndUnknownRole() {
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("newbie", "password123", Set.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("至少选择一个角色");
        when(roleMapper.selectById("GHOST")).thenReturn(null);
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("newbie", "password123", Set.of("GHOST"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("角色不存在");
    }

    @Test
    void createRejectsDuplicateUsernameAndBadPassword() {
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("x", "password123", Set.of("STAFF"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("newbie", "short", Set.of("STAFF"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void disableRunsRbacGuardAndRecordsAudit() {
        when(userMapper.selectById(2L)).thenReturn(user(2L, "staff01", AppUser.STATUS_ENABLED));
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(2L, "STAFF")));
        when(roleMapper.selectList(any())).thenReturn(List.of(role("STAFF", "员工")));

        Optional<AppUserAdminService.UserView> result = service().setEnabled(2L, false, 1L);

        assertThat(result).isPresent();
        assertThat(result.get().enabled()).isFalse();
        verify(rbacGuard).assertDisableKeepsManager(2L);
        verify(auditService).record(eq("user.disable"), eq("user"), eq("2"), any(), eq(null));
    }

    @Test
    void disablingSelfIsRejected() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", AppUser.STATUS_ENABLED));

        assertThatThrownBy(() -> service().setEnabled(1L, false, 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能停用当前登录账号");
        verify(rbacGuard, never()).assertDisableKeepsManager(any(Long.class));
    }

    @Test
    void guardRejectionPropagatesWhenDisablingLastRbacManager() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", AppUser.STATUS_ENABLED));
        doThrow(new IllegalArgumentException("至少保留一个启用的用户拥有 admin:rbac 权限"))
                .when(rbacGuard).assertDisableKeepsManager(1L);

        assertThatThrownBy(() -> service().setEnabled(1L, false, 99L))
                .isInstanceOf(IllegalArgumentException.class);
        verify(userMapper, never()).updateById(any(AppUser.class));
    }

    @Test
    void setRolesReplacesBindingsRunsGuardAndRecordsBeforeAfterDiff() {
        when(userMapper.selectById(2L)).thenReturn(user(2L, "staff01", AppUser.STATUS_ENABLED));
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", "审核员"));
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(2L, "STAFF")));
        when(roleMapper.selectList(any())).thenReturn(List.of(role("reviewer", "审核员")));

        Optional<AppUserAdminService.UserView> result = service().setRoles(2L, Set.of("reviewer"), 1L);

        assertThat(result).isPresent();
        assertThat(result.get().roles()).containsExactly("reviewer");
        verify(rbacGuard).assertRolesChangeKeepsManager(2L, Set.of("reviewer"));
        verify(userRoleMapper).delete(any());
        verify(auditService).record(eq("user.roles.update"), eq("user"), eq("2"), any(),
                org.mockito.ArgumentMatchers.contains("\"before\""));
    }

    @Test
    void setRolesRejectsSelfChangeAndUnchangedIsNoop() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", AppUser.STATUS_ENABLED));
        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", "员工"));
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", "审核员"));
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(1L, "STAFF")));
        when(roleMapper.selectList(any())).thenReturn(List.of(role("STAFF", "员工"), role("reviewer", "审核员")));

        service().setRoles(1L, Set.of("STAFF"), 1L);
        verify(userRoleMapper, never()).delete(any());

        assertThatThrownBy(() -> service().setRoles(1L, Set.of("STAFF", "reviewer"), 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能修改当前登录账号的角色");
    }

    @Test
    void resetPasswordHashesNewPasswordAndAudits() {
        AppUser user = user(2L, "staff01", AppUser.STATUS_ENABLED);
        when(userMapper.selectById(2L)).thenReturn(user);
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(2L, "STAFF")));
        when(roleMapper.selectList(any())).thenReturn(List.of(role("STAFF", "员工")));

        Optional<AppUserAdminService.UserView> result = service().resetPassword(2L, "newpassword123", 1L);

        assertThat(result).isPresent();
        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(userMapper).updateById(captor.capture());
        assertThat(PasswordHasher.matches("newpassword123", captor.getValue().getPasswordHash())).isTrue();
        verify(auditService).record(eq("user.password.reset"), eq("user"), eq("2"), any(), eq(null));
    }

    @Test
    void resetPasswordRejectsSelfMissingAndTooShort() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", AppUser.STATUS_ENABLED));
        assertThatThrownBy(() -> service().resetPassword(1L, "newpassword123", 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("修改本人密码");
        when(userMapper.selectById(9L)).thenReturn(null);
        assertThat(service().resetPassword(9L, "newpassword123", 1L)).isEmpty();
        when(userMapper.selectById(2L)).thenReturn(user(2L, "staff01", AppUser.STATUS_ENABLED));
        assertThatThrownBy(() -> service().resetPassword(2L, "short", 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("密码长度需在 8-128 字符之间");
        verify(userMapper, never()).updateById(any(AppUser.class));
    }
}
