package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.AppUserAdminService;
import io.github.renhaowan.platform.agent.auth.entity.AppRole;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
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

    private AppUserAdminServiceImpl service() {
        return new AppUserAdminServiceImpl(userMapper, roleMapper);
    }

    private static AppRole role(String code, String name) {
        AppRole role = new AppRole();
        role.setCode(code);
        role.setName(name);
        return role;
    }

    private static AppUser user(long id, String username, String role, int status) {
        AppUser user = new AppUser();
        user.setId(id);
        user.setUsername(username);
        user.setRole(role);
        user.setStatus(status);
        user.setCreatedAt(LocalDateTime.now());
        return user;
    }

    @Test
    void createValidatesUsernameAndHashesPassword() {
        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", "员工"));
        when(userMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);

        AppUserAdminService.UserView view = service().create(
                new AppUserAdminService.CreateCommand("newbie", "password123", "STAFF"));

        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(userMapper).insert(captor.capture());
        AppUser saved = captor.getValue();
        assertThat(view.username()).isEqualTo("newbie");
        assertThat(view.roleName()).isEqualTo("员工");
        assertThat(view.enabled()).isTrue();
        assertThat(saved.getStatus()).isEqualTo(AppUser.STATUS_ENABLED);
        assertThat(saved.getPasswordHash()).isNotEqualTo("password123");
        assertThat(PasswordHasher.matches("password123", saved.getPasswordHash())).isTrue();
    }

    @Test
    void createRejectsInvalidInputDuplicateAndUnknownRole() {
        assertThatThrownBy(() -> service().create(new AppUserAdminService.CreateCommand("ab", "password123", "STAFF")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("用户名");
        assertThatThrownBy(() -> service().create(new AppUserAdminService.CreateCommand("newbie", "short", "STAFF")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("密码");

        when(roleMapper.selectById("GHOST")).thenReturn(null);
        assertThatThrownBy(() -> service().create(new AppUserAdminService.CreateCommand("newbie", "password123", "GHOST")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("角色不存在");

        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", "员工"));
        when(userMapper.selectOne(any(QueryWrapper.class))).thenReturn(user(9L, "newbie", "STAFF", 1));
        assertThatThrownBy(() -> service().create(new AppUserAdminService.CreateCommand("newbie", "password123", "STAFF")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("已存在");
        verify(userMapper, never()).insert(any(AppUser.class));
    }

    @Test
    void pageMapsRoleNamesAndReturnsTotal() {
        when(userMapper.selectCount(any(QueryWrapper.class))).thenReturn(2L);
        when(userMapper.selectList(any(QueryWrapper.class)))
                .thenReturn(List.of(user(1L, "admin", "ADMIN", 1), user(2L, "staff01", "STAFF", 1)));
        when(roleMapper.selectList(any(QueryWrapper.class)))
                .thenReturn(List.of(role("ADMIN", "管理员"), role("STAFF", "员工")));

        PageResult<AppUserAdminService.UserView> result =
                service().page(PageQuery.of(1, 10), null, null, null);

        assertThat(result.total()).isEqualTo(2);
        assertThat(result.items()).extracting(AppUserAdminService.UserView::roleName)
                .containsExactly("管理员", "员工");
    }

    @Test
    void pageAppliesKeywordRoleStatusAndLimitToQuery() {
        when(userMapper.selectCount(any(QueryWrapper.class))).thenReturn(1L);
        when(userMapper.selectList(any(QueryWrapper.class))).thenReturn(List.of(user(1L, "admin", "ADMIN", 1)));
        when(roleMapper.selectList(any(QueryWrapper.class))).thenReturn(List.of(role("ADMIN", "管理员")));

        service().page(PageQuery.of(2, 20), "admin", "ADMIN", true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<QueryWrapper<AppUser>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(userMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("LOWER(username) LIKE", "role =", "status =", "ORDER BY id ASC",
                "LIMIT 20 OFFSET 20");
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains("%admin%", "ADMIN", 1);
    }

    @Test
    void pageReturnsEmptyWithoutListQueryWhenCountIsZero() {
        when(userMapper.selectCount(any(QueryWrapper.class))).thenReturn(0L);

        PageResult<AppUserAdminService.UserView> result =
                service().page(PageQuery.of(2, 20), "ghost", "STAFF", true);

        assertThat(result.items()).isEmpty();
        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.size()).isEqualTo(20);
        verify(userMapper, never()).selectList(any(QueryWrapper.class));
    }

    @Test
    void cannotDisableSelf() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", "ADMIN", 1));

        assertThatThrownBy(() -> service().setEnabled(1L, false, 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("当前登录账号");
        verify(userMapper, never()).updateById(any(AppUser.class));
    }

    @Test
    void cannotDisableOrDemoteLastEnabledAdmin() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", "ADMIN", 1));
        when(userMapper.selectCount(any(QueryWrapper.class))).thenReturn(0L);

        assertThatThrownBy(() -> service().setEnabled(1L, false, 99L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("最后一个管理员");
        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", "员工"));
        assertThatThrownBy(() -> service().setRole(1L, "STAFF", 99L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("最后一个管理员");
        verify(userMapper, never()).updateById(any(AppUser.class));
    }

    @Test
    void canDisableOrDemoteAdminWhenAnotherEnabledAdminExists() {
        AppUser admin = user(1L, "admin", "ADMIN", 1);
        when(userMapper.selectById(1L)).thenReturn(admin);
        when(userMapper.selectCount(any(QueryWrapper.class))).thenReturn(1L);
        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", "员工"));
        when(roleMapper.selectList(any(QueryWrapper.class))).thenReturn(List.of(role("STAFF", "员工")));

        Optional<AppUserAdminService.UserView> disabled = service().setEnabled(1L, false, 99L);
        assertThat(disabled).isPresent();
        assertThat(disabled.get().enabled()).isFalse();

        Optional<AppUserAdminService.UserView> demoted = service().setRole(1L, "STAFF", 99L);
        assertThat(demoted).isPresent();
        assertThat(demoted.get().role()).isEqualTo("STAFF");
    }

    @Test
    void setRoleRejectsSelfAndUnknownUser() {
        when(userMapper.selectById(2L)).thenReturn(user(2L, "staff01", "STAFF", 1));
        when(userMapper.selectById(404L)).thenReturn(null);
        when(roleMapper.selectById("ADMIN")).thenReturn(role("ADMIN", "管理员"));

        assertThatThrownBy(() -> service().setRole(2L, "ADMIN", 2L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("当前登录账号");
        assertThat(service().setRole(404L, "ADMIN", 1L)).isEmpty();
    }
}
