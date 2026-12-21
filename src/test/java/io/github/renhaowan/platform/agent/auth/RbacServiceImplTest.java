package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.entity.AppRole;
import io.github.renhaowan.platform.agent.auth.entity.AppRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.impl.RbacServiceImpl;
import io.github.renhaowan.platform.agent.auth.mapper.AppRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolDefinitionMapper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RbacServiceImplTest {

    @Mock
    private AppUserMapper userMapper;
    @Mock
    private AppRoleMapper roleMapper;
    @Mock
    private AppRolePermissionMapper rolePermissionMapper;
    @Mock
    private AppUserRoleMapper userRoleMapper;
    @Mock
    private ToolDefinitionMapper toolDefinitionMapper;
    @Mock
    private RbacAuditService auditService;

    private RbacServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new RbacServiceImpl(userMapper, roleMapper, rolePermissionMapper,
                userRoleMapper, toolDefinitionMapper, auditService);
    }

    @Test
    void loadPrincipalMergesPermissionsOfAllRoles() {
        when(userMapper.selectById(7L)).thenReturn(user("zhang", AppUser.STATUS_ENABLED));
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(7L, "STAFF"), binding(7L, "APPROVER")));
        when(rolePermissionMapper.selectList(any()))
                .thenReturn(List.of(permission("STAFF", "booking:cancel"), permission("APPROVER", "expense:approve")));

        Optional<UserPrincipal> principal = service.loadPrincipal(7L);

        assertThat(principal).isPresent();
        assertThat(principal.get().uid()).isEqualTo(7L);
        assertThat(principal.get().username()).isEqualTo("zhang");
        assertThat(principal.get().roles()).containsExactlyInAnyOrder("STAFF", "APPROVER");
        assertThat(principal.get().permissions()).containsExactlyInAnyOrder("booking:cancel", "expense:approve");
    }

    @Test
    void disabledOrRemovedAccountsLoadNothing() {
        when(userMapper.selectById(1L)).thenReturn(user("a", 0));
        when(userMapper.selectById(2L)).thenReturn(null);

        assertThat(service.loadPrincipal(1L)).isEmpty();
        assertThat(service.loadPrincipal(2L)).isEmpty();
    }

    @Test
    void rolelessAccountLoadsWithEmptyRolesAndPermissions() {
        when(userMapper.selectById(3L)).thenReturn(user("c", AppUser.STATUS_ENABLED));
        when(userRoleMapper.selectList(any())).thenReturn(List.of());

        Optional<UserPrincipal> principal = service.loadPrincipal(3L);

        assertThat(principal).isPresent();
        assertThat(principal.get().roles()).isEmpty();
        assertThat(principal.get().permissions()).isEmpty();
    }

    @Test
    void rolesOfUserSkipsBlankRowsAndPermissionsOfRolesSkipsBlankRows() {
        when(userRoleMapper.selectList(any())).thenReturn(List.of(binding(7L, "STAFF"), binding(7L, " "), binding(7L, null)));
        when(rolePermissionMapper.selectList(any())).thenReturn(List.of(permission("STAFF", "booking:cancel"), permission("STAFF", " "), permission("STAFF", null)));

        assertThat(service.rolesOfUser(7L)).containsExactly("STAFF");
        assertThat(service.permissionsOfRoles(Set.of("STAFF"))).containsExactly("booking:cancel");
        assertThat(service.permissionsOfRoles(Set.of())).isEmpty();
    }

    @Test
    void listRolesIncludesPermissionsAndUserCount() {
        when(roleMapper.selectList(any())).thenReturn(List.of(role("ADMIN", 1), role("STAFF", 1)));
        when(rolePermissionMapper.selectList(any())).thenReturn(List.of(permission("ADMIN", "*")));
        when(userRoleMapper.selectList(isNull()))
                .thenReturn(List.of(binding(1L, "ADMIN"), binding(2L, "STAFF"), binding(3L, "STAFF")));

        List<RbacService.RoleView> roles = service.listRoles();

        assertThat(roles).hasSize(2);
        assertThat(roles.get(0).userCount()).isEqualTo(1L);
        assertThat(roles.get(1).userCount()).isEqualTo(2L);
        assertThat(roles.get(0).permissions()).containsExactly("*");
    }

    @Test
    void createRoleValidatesCodeNameAndUniqueness() {
        when(roleMapper.selectById("reviewer")).thenReturn(null);

        RbacService.RoleView created = service.createRole(new RbacService.RoleCommand("reviewer", "审核员", "报销审核"));

        assertThat(created.code()).isEqualTo("reviewer");
        assertThat(created.builtin()).isFalse();
        verify(roleMapper).insert(any(AppRole.class));
        verify(auditService).record(eq("role.create"), eq("role"), eq("reviewer"), any(), isNull());
        assertThatThrownBy(() -> service.createRole(new RbacService.RoleCommand("1bad", "x", "")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.createRole(new RbacService.RoleCommand("reviewer", " ", "")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void createRoleRejectsDuplicate() {
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", 0));

        assertThatThrownBy(() -> service.createRole(new RbacService.RoleCommand("reviewer", "审核员", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("角色已存在");
    }

    @Test
    void builtinRolesCannotBeUpdatedOrDeleted() {
        when(roleMapper.selectById("ADMIN")).thenReturn(role("ADMIN", 1));

        assertThatThrownBy(() -> service.updateRole("ADMIN", new RbacService.RoleUpdateCommand("改名", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("内置角色");
        assertThatThrownBy(() -> service.deleteRole("ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("内置角色");
        verify(roleMapper, never()).deleteById(any(String.class));
    }

    @Test
    void customRoleInUseCannotBeDeleted() {
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", 0));
        when(userRoleMapper.selectCount(any())).thenReturn(2L);

        assertThatThrownBy(() -> service.deleteRole("reviewer"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能删除");
        verify(roleMapper, never()).deleteById(any(String.class));
    }

    @Test
    void unusedCustomRoleIsDeletedWithItsPermissions() {
        when(roleMapper.selectById("reviewer")).thenReturn(role("reviewer", 0));
        when(userRoleMapper.selectCount(any())).thenReturn(0L);

        service.deleteRole("reviewer");

        verify(rolePermissionMapper).delete(any());
        verify(roleMapper).deleteById("reviewer");
        verify(auditService).record(eq("role.delete"), eq("role"), eq("reviewer"), any(), isNull());
    }

    @Test
    void replacePermissionsRejectsInvalidCodesAndRecordsDiff() {
        when(roleMapper.selectById("STAFF")).thenReturn(role("STAFF", 1));
        when(rolePermissionMapper.selectList(any())).thenReturn(List.of(permission("STAFF", "booking:cancel")));

        assertThatThrownBy(() -> service.replacePermissions("STAFF", Set.of("Not A Code")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("权限码格式不合法");
        verify(rolePermissionMapper, never()).delete(any());

        service.replacePermissions("STAFF", Set.of("booking:list", "expense:*"));

        verify(rolePermissionMapper).delete(any());
        org.mockito.ArgumentCaptor<AppRolePermission> captor = org.mockito.ArgumentCaptor.forClass(AppRolePermission.class);
        verify(rolePermissionMapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        assertThat(captor.getAllValues()).extracting(AppRolePermission::getPermissionCode)
                .containsExactlyInAnyOrder("booking:list", "expense:*");
        verify(auditService).record(eq("role.permissions.update"), eq("role"), eq("STAFF"), any(), any());
    }

    @Test
    void unknownRoleYieldsRoleNotFound() {
        when(roleMapper.selectById("GHOST")).thenReturn(null);

        assertThatThrownBy(() -> service.replacePermissions("GHOST", Set.of("admin:users")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("角色不存在");
    }

    @Test
    void permissionCatalogGroupsPlatformContractsAndStale() {
        when(toolDefinitionMapper.selectList(any())).thenReturn(List.of(
                tool("booking", "booking:cancel"), tool("booking", "booking:cancel"), tool("booking", "booking:list"),
                tool("expense", "expense:approve")));
        when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(
                permission("STAFF", "booking:cancel"), permission("STAFF", "booking:old")));

        RbacService.PermissionCatalogView catalog = service.permissionCatalog();

        assertThat(catalog.groups()).extracting(RbacService.PermissionGroup::key)
                .containsExactly("platform", "source:booking", "source:expense", "stale");
        RbacService.PermissionGroup platform = catalog.groups().get(0);
        assertThat(platform.permissions()).hasSize(PlatformPermission.values().length);
        assertThat(platform.permissions()).extracting(RbacService.PermissionItem::code)
                .contains("admin:users", "admin:rbac")
                .doesNotContain("admin:console");
        RbacService.PermissionGroup booking = catalog.groups().get(1);
        assertThat(booking.title()).isEqualTo("业务系统 · booking");
        assertThat(booking.permissions()).extracting(RbacService.PermissionItem::code)
                .containsExactly("booking:cancel", "booking:list");
        assertThat(booking.permissions().get(0).referencedByTools()).isEqualTo(2);
        RbacService.PermissionGroup stale = catalog.groups().get(3);
        assertThat(stale.permissions()).singleElement()
                .satisfies(item -> {
                    assertThat(item.code()).isEqualTo("booking:old");
                    assertThat(item.stale()).isTrue();
                });
    }

    @Test
    void permissionCatalogDoesNotMarkValidWildcardGrantsAsStale() {
        when(toolDefinitionMapper.selectList(any())).thenReturn(List.of(tool("booking", "booking:cancel")));
        when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(
                permission("ADMIN", "*"), permission("STAFF", "booking:*")));

        RbacService.PermissionCatalogView catalog = service.permissionCatalog();

        assertThat(catalog.groups()).extracting(RbacService.PermissionGroup::key)
                .containsExactly("platform", "source:booking");
    }

    @Test
    void permissionCatalogMarksUnmatchedPrefixWildcardAsStale() {
        when(toolDefinitionMapper.selectList(any())).thenReturn(List.of(tool("booking", "booking:cancel")));
        when(rolePermissionMapper.selectList(isNull())).thenReturn(List.of(
                permission("STAFF", "expense:*"), permission("STAFF", "booking:*")));

        RbacService.PermissionCatalogView catalog = service.permissionCatalog();

        assertThat(catalog.groups()).extracting(RbacService.PermissionGroup::key)
                .containsExactly("platform", "source:booking", "stale");
        RbacService.PermissionGroup stale = catalog.groups().get(2);
        assertThat(stale.permissions()).extracting(RbacService.PermissionItem::code)
                .containsExactly("expense:*");
    }

    private static AppUser user(String username, int status) {
        AppUser user = new AppUser();
        user.setId(7L);
        user.setUsername(username);
        user.setStatus(status);
        return user;
    }

    private static AppUserRole binding(long userId, String roleCode) {
        AppUserRole row = new AppUserRole();
        row.setUserId(userId);
        row.setRoleCode(roleCode);
        return row;
    }

    private static AppRole role(String code, int builtin) {
        AppRole role = new AppRole();
        role.setCode(code);
        role.setName(code);
        role.setDescription(code + " 描述");
        role.setBuiltin(builtin);
        role.setSeeded(1);
        return role;
    }

    private static AppRolePermission permission(String roleCode, String permissionCode) {
        AppRolePermission permission = new AppRolePermission();
        permission.setRoleCode(roleCode);
        permission.setPermissionCode(permissionCode);
        return permission;
    }

    private static ToolDefinition tool(String sourceKey, String requiredPermission) {
        ToolDefinition tool = new ToolDefinition();
        tool.setSourceKey(sourceKey);
        tool.setContractRequiredPermission(requiredPermission);
        return tool;
    }
}
