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
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.BusinessRole;
import io.github.renhaowan.platform.agent.auth.entity.PlatformRole;
import io.github.renhaowan.platform.agent.auth.entity.UserBusinessRole;
import io.github.renhaowan.platform.agent.auth.entity.UserPlatformRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.BusinessRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.PlatformRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserBusinessRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserPlatformRoleMapper;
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
    private PlatformRoleMapper platformRoleMapper;
    @Mock
    private BusinessRoleMapper businessRoleMapper;
    @Mock
    private UserPlatformRoleMapper userPlatformRoleMapper;
    @Mock
    private UserBusinessRoleMapper userBusinessRoleMapper;
    @Mock
    private UserIdentityService userIdentityService;
    @Mock
    private RbacGuard rbacGuard;
    @Mock
    private RbacAuditService auditService;
    @Mock
    private UserDeletionService userDeletionService;

    private AppUserAdminServiceImpl service() {
        return new AppUserAdminServiceImpl(userMapper, platformRoleMapper, businessRoleMapper,
                userPlatformRoleMapper, userBusinessRoleMapper, userIdentityService, rbacGuard, auditService,
                userDeletionService);
    }

    private static PlatformRole platformRole(String code, String name) {
        PlatformRole role = new PlatformRole();
        role.setCode(code);
        role.setName(name);
        return role;
    }

    private static BusinessRole businessRole(String code, String name) {
        BusinessRole role = new BusinessRole();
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

    private static UserPlatformRole platformBinding(long userId, String roleCode) {
        UserPlatformRole row = new UserPlatformRole();
        row.setUserId(userId);
        row.setRoleCode(roleCode);
        return row;
    }

    private static UserBusinessRole businessBinding(long userId, String roleCode) {
        UserBusinessRole row = new UserBusinessRole();
        row.setUserId(userId);
        row.setRoleCode(roleCode);
        return row;
    }

    @Test
    void createValidatesUsernameAndHashesPasswordAndBindsBothRoleDomains() {
        when(platformRoleMapper.selectById("OPS")).thenReturn(platformRole("OPS", "运维"));
        when(businessRoleMapper.selectById("STAFF")).thenReturn(businessRole("STAFF", "员工"));
        when(businessRoleMapper.selectById("reviewer")).thenReturn(businessRole("reviewer", "审核员"));
        when(userMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);
        when(platformRoleMapper.selectList(any())).thenReturn(List.of(platformRole("OPS", "运维")));
        when(businessRoleMapper.selectList(any())).thenReturn(List.of(
                businessRole("STAFF", "员工"), businessRole("reviewer", "审核员")));
        doAnswer(invocation -> {
            ((AppUser) invocation.getArgument(0)).setId(99L);
            return 1;
        }).when(userMapper).insert(any(AppUser.class));

        AppUserAdminService.UserView view = service().create(
                new AppUserAdminService.CreateCommand("newbie", "password123",
                        Set.of("OPS"), Set.of("STAFF", "reviewer")));

        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(userMapper).insert(captor.capture());
        assertThat(PasswordHasher.matches("password123", captor.getValue().getPasswordHash())).isTrue();
        verify(userIdentityService).provisionForNewPlatformUser(99L, "newbie");
        ArgumentCaptor<UserPlatformRole> platformBindings = ArgumentCaptor.forClass(UserPlatformRole.class);
        verify(userPlatformRoleMapper).insert(platformBindings.capture());
        assertThat(platformBindings.getValue().getRoleCode()).isEqualTo("OPS");
        ArgumentCaptor<UserBusinessRole> businessBindings = ArgumentCaptor.forClass(UserBusinessRole.class);
        verify(userBusinessRoleMapper, org.mockito.Mockito.times(2)).insert(businessBindings.capture());
        assertThat(businessBindings.getAllValues()).extracting(UserBusinessRole::getRoleCode)
                .containsExactlyInAnyOrder("STAFF", "reviewer");
        assertThat(view.platformRoles()).containsExactly("OPS");
        assertThat(view.platformRoleNames()).containsExactly("运维");
        assertThat(view.businessRoles()).containsExactlyInAnyOrder("STAFF", "reviewer");
        assertThat(view.businessRoleNames()).containsExactlyInAnyOrder("员工", "审核员");
        assertThat(view.enabled()).isTrue();
        verify(auditService).record(eq("user.create"), eq("user"), any(), any(), eq(null));
    }

    @Test
    void createAllowsEmptyRolesAndRejectsUnknownRoles() {
        when(userMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);
        doAnswer(invocation -> {
            ((AppUser) invocation.getArgument(0)).setId(99L);
            return 1;
        }).when(userMapper).insert(any(AppUser.class));

        AppUserAdminService.UserView view = service().create(
                new AppUserAdminService.CreateCommand("newbie", "password123", Set.of(), Set.of()));
        assertThat(view.platformRoles()).isEmpty();
        assertThat(view.businessRoles()).isEmpty();

        when(platformRoleMapper.selectById("GHOST")).thenReturn(null);
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("newbie2", "password123", Set.of("GHOST"), Set.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("平台角色不存在");
        when(businessRoleMapper.selectById("GHOST")).thenReturn(null);
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("newbie3", "password123", Set.of(), Set.of("GHOST"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("业务角色不存在");
    }

    @Test
    void createRejectsDuplicateUsernameAndBadPassword() {
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("x", "password123", Set.of(), Set.of())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service().create(
                new AppUserAdminService.CreateCommand("newbie", "short", Set.of(), Set.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void disableRunsRbacGuardAndRecordsAudit() {
        when(userMapper.selectById(2L)).thenReturn(user(2L, "staff01", AppUser.STATUS_ENABLED));
        when(userPlatformRoleMapper.selectList(any())).thenReturn(List.of());
        when(userBusinessRoleMapper.selectList(any())).thenReturn(List.of(businessBinding(2L, "STAFF")));
        when(platformRoleMapper.selectList(any())).thenReturn(List.of());
        when(businessRoleMapper.selectList(any())).thenReturn(List.of(businessRole("STAFF", "员工")));

        Optional<AppUserAdminService.UserView> result = service().setEnabled(2L, false, 1L);

        assertThat(result).isPresent();
        assertThat(result.get().enabled()).isFalse();
        assertThat(result.get().businessRoles()).containsExactly("STAFF");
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
    void setRolesReplacesBothBindingsRunsPlatformGuardAndRecordsBeforeAfterDiff() {
        when(userMapper.selectById(2L)).thenReturn(user(2L, "staff01", AppUser.STATUS_ENABLED));
        when(platformRoleMapper.selectById("OPS")).thenReturn(platformRole("OPS", "运维"));
        when(businessRoleMapper.selectById("reviewer")).thenReturn(businessRole("reviewer", "审核员"));
        when(userPlatformRoleMapper.selectList(any())).thenReturn(List.of());
        when(userBusinessRoleMapper.selectList(any())).thenReturn(List.of(businessBinding(2L, "STAFF")));
        when(platformRoleMapper.selectList(any())).thenReturn(List.of(platformRole("OPS", "运维")));
        when(businessRoleMapper.selectList(any())).thenReturn(List.of(businessRole("reviewer", "审核员")));

        Optional<AppUserAdminService.UserView> result =
                service().setRoles(2L, Set.of("OPS"), Set.of("reviewer"), 1L);

        assertThat(result).isPresent();
        assertThat(result.get().platformRoles()).containsExactly("OPS");
        assertThat(result.get().businessRoles()).containsExactly("reviewer");
        verify(rbacGuard).assertRolesChangeKeepsManager(2L, Set.of("OPS"));
        verify(userPlatformRoleMapper).delete(any());
        verify(userBusinessRoleMapper).delete(any());
        verify(userPlatformRoleMapper).insert(any(UserPlatformRole.class));
        verify(userBusinessRoleMapper).insert(any(UserBusinessRole.class));
        verify(auditService).record(eq("user.roles.update"), eq("user"), eq("2"), any(),
                org.mockito.ArgumentMatchers.contains("\"platformRoles\""));
    }

    @Test
    void setRolesRejectsSelfChangeAndUnchangedIsNoop() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", AppUser.STATUS_ENABLED));
        when(platformRoleMapper.selectById("OPS")).thenReturn(platformRole("OPS", "运维"));
        when(businessRoleMapper.selectById("STAFF")).thenReturn(businessRole("STAFF", "员工"));
        when(userPlatformRoleMapper.selectList(any())).thenReturn(List.of(platformBinding(1L, "OPS")));
        when(userBusinessRoleMapper.selectList(any())).thenReturn(List.of(businessBinding(1L, "STAFF")));
        when(platformRoleMapper.selectList(any())).thenReturn(List.of(platformRole("OPS", "运维")));
        when(businessRoleMapper.selectList(any())).thenReturn(List.of(businessRole("STAFF", "员工")));

        service().setRoles(1L, Set.of("OPS"), Set.of("STAFF"), 1L);
        verify(userPlatformRoleMapper, never()).delete(any());
        verify(userBusinessRoleMapper, never()).delete(any());

        assertThatThrownBy(() -> service().setRoles(1L, Set.of("OPS"), Set.of(), 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能修改当前登录账号的角色");
    }

    @Test
    void resetPasswordHashesNewPasswordAndAudits() {
        AppUser user = user(2L, "staff01", AppUser.STATUS_ENABLED);
        when(userMapper.selectById(2L)).thenReturn(user);
        when(userPlatformRoleMapper.selectList(any())).thenReturn(List.of());
        when(userBusinessRoleMapper.selectList(any())).thenReturn(List.of(businessBinding(2L, "STAFF")));
        when(platformRoleMapper.selectList(any())).thenReturn(List.of());
        when(businessRoleMapper.selectList(any())).thenReturn(List.of(businessRole("STAFF", "员工")));

        Optional<AppUserAdminService.UserView> result = service().resetPassword(2L, "newpassword123", 1L);

        assertThat(result).isPresent();
        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(userMapper).updateById(captor.capture());
        assertThat(PasswordHasher.matches("newpassword123", captor.getValue().getPasswordHash())).isTrue();
        verify(auditService).record(eq("user.password.reset"), eq("user"), eq("2"), any(), eq(null));
    }

    @Test
    void deleteDelegatesToDeletionService() {
        when(userDeletionService.delete(2L, 1L)).thenReturn(true);
        assertThat(service().delete(2L, 1L)).isTrue();
        verify(userDeletionService).delete(2L, 1L);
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
