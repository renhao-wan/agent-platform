package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.BusinessRole;
import io.github.renhaowan.platform.agent.auth.entity.BusinessRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.PlatformRole;
import io.github.renhaowan.platform.agent.auth.entity.PlatformRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.UserBusinessRole;
import io.github.renhaowan.platform.agent.auth.entity.UserPlatformRole;
import io.github.renhaowan.platform.agent.auth.impl.RbacServiceImpl;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.BusinessRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.BusinessRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.PlatformRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.PlatformRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserBusinessRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserPlatformRoleMapper;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolDefinitionMapper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RbacServiceImplTest {

    @Mock
    private AppUserMapper userMapper;
    @Mock
    private PlatformRoleMapper platformRoleMapper;
    @Mock
    private PlatformRolePermissionMapper platformRolePermissionMapper;
    @Mock
    private UserPlatformRoleMapper userPlatformRoleMapper;
    @Mock
    private BusinessRoleMapper businessRoleMapper;
    @Mock
    private BusinessRolePermissionMapper businessRolePermissionMapper;
    @Mock
    private UserBusinessRoleMapper userBusinessRoleMapper;
    @Mock
    private ToolDefinitionMapper toolDefinitionMapper;
    @Mock
    private RbacAuditService auditService;

    private RbacServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new RbacServiceImpl(userMapper,
                platformRoleMapper, platformRolePermissionMapper, userPlatformRoleMapper,
                businessRoleMapper, businessRolePermissionMapper, userBusinessRoleMapper,
                toolDefinitionMapper, auditService);
    }

    @Test
    void loadPrincipalKeepsPlatformAndBusinessPermissionsSeparate() {
        when(userMapper.selectById(7L)).thenReturn(user("zhang", AppUser.STATUS_ENABLED));
        when(userPlatformRoleMapper.selectList(any())).thenReturn(List.of(platformBinding(7L, "ADMIN")));
        when(userBusinessRoleMapper.selectList(any())).thenReturn(List.of(
                businessBinding(7L, "STAFF"), businessBinding(7L, "APPROVER")));
        when(platformRolePermissionMapper.selectList(any()))
                .thenReturn(List.of(platformPermission("ADMIN", "*")));
        when(businessRolePermissionMapper.selectList(any())).thenReturn(List.of(
                businessPermission("STAFF", "booking:cancel"),
                businessPermission("APPROVER", "expense:approve")));

        Optional<UserPrincipal> principal = service.loadPrincipal(7L);

        assertThat(principal).isPresent();
        assertThat(principal.get().uid()).isEqualTo(7L);
        assertThat(principal.get().username()).isEqualTo("zhang");
        assertThat(principal.get().platformRoles()).containsExactly("ADMIN");
        assertThat(principal.get().businessRoles()).containsExactlyInAnyOrder("STAFF", "APPROVER");
        assertThat(principal.get().platformPermissions()).containsExactly("*");
        assertThat(principal.get().businessPermissions())
                .containsExactlyInAnyOrder("booking:cancel", "expense:approve");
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
        when(userPlatformRoleMapper.selectList(any())).thenReturn(List.of());
        when(userBusinessRoleMapper.selectList(any())).thenReturn(List.of());

        Optional<UserPrincipal> principal = service.loadPrincipal(3L);

        assertThat(principal).isPresent();
        assertThat(principal.get().platformRoles()).isEmpty();
        assertThat(principal.get().businessRoles()).isEmpty();
        assertThat(principal.get().platformPermissions()).isEmpty();
        assertThat(principal.get().businessPermissions()).isEmpty();
    }

    @Test
    void roleAndPermissionLookupsSkipBlankRows() {
        when(userPlatformRoleMapper.selectList(any())).thenReturn(List.of(
                platformBinding(7L, "ADMIN"), platformBinding(7L, " "), platformBinding(7L, null)));
        when(userBusinessRoleMapper.selectList(any())).thenReturn(List.of(
                businessBinding(7L, "STAFF"), businessBinding(7L, null)));
        when(platformRolePermissionMapper.selectList(any())).thenReturn(List.of(
                platformPermission("ADMIN", "admin:users"), platformPermission("ADMIN", " ")));
        when(businessRolePermissionMapper.selectList(any())).thenReturn(List.of(
                businessPermission("STAFF", "booking:cancel"), businessPermission("STAFF", null)));

        assertThat(service.platformRolesOfUser(7L)).containsExactly("ADMIN");
        assertThat(service.businessRolesOfUser(7L)).containsExactly("STAFF");
        assertThat(service.platformPermissionsOfRoles(Set.of("ADMIN"))).containsExactly("admin:users");
        assertThat(service.businessPermissionsOfRoles(Set.of("STAFF"))).containsExactly("booking:cancel");
        assertThat(service.platformPermissionsOfRoles(Set.of())).isEmpty();
        assertThat(service.businessPermissionsOfRoles(Set.of())).isEmpty();
    }

    @Test
    void listPlatformRolesIncludesPermissionsAndUserCount() {
        when(platformRoleMapper.selectList(any())).thenReturn(List.of(
                platformRole("ADMIN", 1), platformRole("OPS", 0)));
        when(platformRolePermissionMapper.selectList(isNull())).thenReturn(List.of(
                platformPermission("ADMIN", "*")));
        when(userPlatformRoleMapper.selectList(isNull())).thenReturn(List.of(
                platformBinding(1L, "ADMIN"), platformBinding(2L, "OPS"), platformBinding(3L, "OPS")));

        List<RbacService.RoleView> roles = service.listPlatformRoles();

        assertThat(roles).hasSize(2);
        assertThat(roles.get(0).userCount()).isEqualTo(1L);
        assertThat(roles.get(1).userCount()).isEqualTo(2L);
        assertThat(roles.get(0).permissions()).containsExactly("*");
    }

    @Test
    void listBusinessRolesIncludesToolPermissionsAndUserCount() {
        when(businessRoleMapper.selectList(any())).thenReturn(List.of(
                businessRole("STAFF", 1), businessRole("APPROVER", 0)));
        when(businessRolePermissionMapper.selectList(isNull())).thenReturn(List.of(
                businessPermission("STAFF", "booking:cancel")));
        when(userBusinessRoleMapper.selectList(isNull())).thenReturn(List.of(
                businessBinding(1L, "STAFF"), businessBinding(2L, "APPROVER"), businessBinding(3L, "APPROVER")));

        List<RbacService.RoleView> roles = service.listBusinessRoles();

        assertThat(roles).hasSize(2);
        assertThat(roles.get(0).permissions()).containsExactly("booking:cancel");
        assertThat(roles.get(1).userCount()).isEqualTo(2L);
    }

    @Test
    void createPlatformRoleValidatesCodeNameAndUniquenessAcrossDomains() {
        when(platformRoleMapper.selectById("reviewer")).thenReturn(null);
        when(businessRoleMapper.selectById("reviewer")).thenReturn(null);

        RbacService.RoleView created = service.createPlatformRole(
                new RbacService.RoleCommand("reviewer", "审核员", "平台审核"));

        assertThat(created.code()).isEqualTo("reviewer");
        assertThat(created.builtin()).isFalse();
        verify(platformRoleMapper).insert(any(PlatformRole.class));
        verify(auditService).record(eq("platform-role.create"), eq("platform-role"),
                eq("reviewer"), any(), isNull());
        assertThatThrownBy(() -> service.createPlatformRole(
                new RbacService.RoleCommand("1bad", "x", "")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.createPlatformRole(
                new RbacService.RoleCommand("reviewer", " ", "")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void createRoleRejectsDuplicateAcrossPlatformAndBusinessDomains() {
        when(platformRoleMapper.selectById("reviewer")).thenReturn(null);
        when(businessRoleMapper.selectById("reviewer")).thenReturn(businessRole("reviewer", 0));

        assertThatThrownBy(() -> service.createPlatformRole(
                new RbacService.RoleCommand("reviewer", "审核员", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("角色已存在");
        assertThatThrownBy(() -> service.createBusinessRole(
                new RbacService.RoleCommand("reviewer", "审核员", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("角色已存在");
    }

    @Test
    void builtinRolesCannotBeUpdatedOrDeleted() {
        when(platformRoleMapper.selectById("ADMIN")).thenReturn(platformRole("ADMIN", 1));
        when(businessRoleMapper.selectById("STAFF")).thenReturn(businessRole("STAFF", 1));

        assertThatThrownBy(() -> service.updatePlatformRole("ADMIN",
                new RbacService.RoleUpdateCommand("改名", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("内置角色");
        assertThatThrownBy(() -> service.deletePlatformRole("ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("内置角色");
        assertThatThrownBy(() -> service.updateBusinessRole("STAFF",
                new RbacService.RoleUpdateCommand("改名", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("内置角色");
        assertThatThrownBy(() -> service.deleteBusinessRole("STAFF"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("内置角色");
        verify(platformRoleMapper, never()).deleteById(any(String.class));
        verify(businessRoleMapper, never()).deleteById(any(String.class));
    }

    @Test
    void customRoleInUseCannotBeDeleted() {
        when(platformRoleMapper.selectById("reviewer")).thenReturn(platformRole("reviewer", 0));
        when(userPlatformRoleMapper.selectCount(any())).thenReturn(2L);

        assertThatThrownBy(() -> service.deletePlatformRole("reviewer"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能删除");
        verify(platformRoleMapper, never()).deleteById(any(String.class));
    }

    @Test
    void unusedCustomRoleIsDeletedWithItsPermissions() {
        when(businessRoleMapper.selectById("reviewer")).thenReturn(businessRole("reviewer", 0));
        when(userBusinessRoleMapper.selectCount(any())).thenReturn(0L);

        service.deleteBusinessRole("reviewer");

        verify(businessRolePermissionMapper).delete(any());
        verify(businessRoleMapper).deleteById("reviewer");
        verify(auditService).record(eq("business-role.delete"), eq("business-role"),
                eq("reviewer"), any(), isNull());
    }

    @Test
    void replacePlatformPermissionsOnlyAcceptsRegisteredPlatformCodes() {
        when(platformRoleMapper.selectById("OPS")).thenReturn(platformRole("OPS", 0));
        when(platformRolePermissionMapper.selectList(any())).thenReturn(List.of(
                platformPermission("OPS", "admin:users")));

        assertThatThrownBy(() -> service.replacePlatformPermissions("OPS", Set.of("booking:cancel")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("平台权限码未登记");
        assertThatThrownBy(() -> service.replacePlatformPermissions("OPS", Set.of("Not A Code")))
                .isInstanceOf(IllegalArgumentException.class);
        verify(platformRolePermissionMapper, never()).delete(any());

        service.replacePlatformPermissions("OPS", Set.of("admin:users", "admin:*"));

        verify(platformRolePermissionMapper).delete(any());
        ArgumentCaptor<PlatformRolePermission> captor =
                ArgumentCaptor.forClass(PlatformRolePermission.class);
        verify(platformRolePermissionMapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        assertThat(captor.getAllValues()).extracting(PlatformRolePermission::getPermissionCode)
                .containsExactlyInAnyOrder("admin:users", "admin:*");
        verify(auditService).record(eq("platform-role.permissions.update"), eq("platform-role"),
                eq("OPS"), any(), any());
    }

    @Test
    void replaceBusinessPermissionsValidatesSyntaxAndRecordsDiff() {
        when(businessRoleMapper.selectById("STAFF")).thenReturn(businessRole("STAFF", 1));
        when(businessRolePermissionMapper.selectList(any())).thenReturn(List.of(
                businessPermission("STAFF", "booking:cancel")));

        assertThatThrownBy(() -> service.replaceBusinessPermissions("STAFF", Set.of("Not A Code")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("权限码格式不合法");
        verify(businessRolePermissionMapper, never()).delete(any());

        service.replaceBusinessPermissions("STAFF", Set.of("booking:list", "expense:*"));

        verify(businessRolePermissionMapper).delete(any());
        ArgumentCaptor<BusinessRolePermission> captor =
                ArgumentCaptor.forClass(BusinessRolePermission.class);
        verify(businessRolePermissionMapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        assertThat(captor.getAllValues()).extracting(BusinessRolePermission::getPermissionCode)
                .containsExactlyInAnyOrder("booking:list", "expense:*");
        verify(auditService).record(eq("business-role.permissions.update"), eq("business-role"),
                eq("STAFF"), any(), any());
    }

    @Test
    void unknownRoleYieldsRoleNotFound() {
        when(platformRoleMapper.selectById("GHOST")).thenReturn(null);
        when(businessRoleMapper.selectById("GHOST")).thenReturn(null);

        assertThatThrownBy(() -> service.replacePlatformPermissions("GHOST", Set.of("admin:users")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("角色不存在");
        assertThatThrownBy(() -> service.replaceBusinessPermissions("GHOST", Set.of("booking:list")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("角色不存在");
    }

    @Test
    void platformPermissionCatalogContainsOnlyPlatformPermissionsAndStalePlatformGrants() {
        when(platformRolePermissionMapper.selectList(isNull())).thenReturn(List.of(
                platformPermission("ADMIN", "*"),
                platformPermission("OPS", "admin:*"),
                platformPermission("OPS", "admin:old")));

        RbacService.PermissionCatalogView catalog = service.platformPermissionCatalog();

        assertThat(catalog.groups()).extracting(RbacService.PermissionGroup::key)
                .containsExactly("platform", "stale");
        RbacService.PermissionGroup platform = catalog.groups().get(0);
        assertThat(platform.permissions()).hasSize(PlatformPermission.values().length);
        assertThat(platform.permissions()).extracting(RbacService.PermissionItem::code)
                .contains("admin:users", "admin:rbac", "admin:tool-permissions")
                .doesNotContain("admin:console", "booking:cancel");
        RbacService.PermissionGroup stale = catalog.groups().get(1);
        assertThat(stale.permissions()).singleElement()
                .satisfies(item -> {
                    assertThat(item.code()).isEqualTo("admin:old");
                    assertThat(item.stale()).isTrue();
                });
    }

    @Test
    void businessPermissionCatalogGroupsBySourceWithOriginAndStaleBusinessGrants() {
        ToolDefinition contractCancel = tool("booking", "booking:cancel");
        ToolDefinition manualCancel = tool("booking", "booking:cancel");
        manualCancel.setPermissionOverridden(1);
        manualCancel.setRequiredPermission("booking:cancel");
        ToolDefinition retained = tool("booking", null);
        retained.setPermissionReviewRequired(1);
        retained.setRetainedRequiredPermission("booking:retained");
        when(toolDefinitionMapper.selectList(any())).thenReturn(List.of(
                contractCancel, manualCancel,
                tool("booking", "booking:list"),
                retained,
                tool("expense", "expense:approve")));
        when(businessRolePermissionMapper.selectList(isNull())).thenReturn(List.of(
                businessPermission("STAFF", "booking:cancel"),
                businessPermission("STAFF", "booking:old"),
                businessPermission("STAFF", "booking:*"),
                businessPermission("STAFF", "repair:*")));

        RbacService.PermissionCatalogView catalog = service.businessPermissionCatalog();

        assertThat(catalog.groups()).extracting(RbacService.PermissionGroup::key)
                .containsExactly("source:booking", "source:expense", "stale");
        RbacService.PermissionGroup booking = catalog.groups().get(0);
        assertThat(booking.title()).isEqualTo("业务系统 · booking");
        assertThat(booking.permissions()).extracting(RbacService.PermissionItem::code)
                .containsExactly("booking:cancel", "booking:list", "booking:retained");
        RbacService.PermissionItem cancel = booking.permissions().get(0);
        assertThat(cancel.referencedByTools()).isEqualTo(2);
        assertThat(cancel.source()).isEqualTo("mixed");
        assertThat(booking.permissions().get(2).source()).isEqualTo("retained");
        RbacService.PermissionGroup stale = catalog.groups().get(2);
        assertThat(stale.permissions()).extracting(RbacService.PermissionItem::code)
                .containsExactly("booking:old", "repair:*");
    }

    @Test
    void businessCatalogDoesNotMarkValidWildcardGrantsAsStale() {
        when(toolDefinitionMapper.selectList(any())).thenReturn(List.of(tool("booking", "booking:cancel")));
        when(businessRolePermissionMapper.selectList(isNull())).thenReturn(List.of(
                businessPermission("STAFF", "booking:*")));

        RbacService.PermissionCatalogView catalog = service.businessPermissionCatalog();

        assertThat(catalog.groups()).extracting(RbacService.PermissionGroup::key)
                .containsExactly("source:booking");
    }

    private static AppUser user(String username, int status) {
        AppUser user = new AppUser();
        user.setId(7L);
        user.setUsername(username);
        user.setStatus(status);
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

    private static PlatformRole platformRole(String code, int builtin) {
        PlatformRole role = new PlatformRole();
        role.setCode(code);
        role.setName(code);
        role.setDescription(code + " 描述");
        role.setBuiltin(builtin);
        role.setSeeded(1);
        return role;
    }

    private static BusinessRole businessRole(String code, int builtin) {
        BusinessRole role = new BusinessRole();
        role.setCode(code);
        role.setName(code);
        role.setDescription(code + " 描述");
        role.setBuiltin(builtin);
        role.setSeeded(1);
        return role;
    }

    private static PlatformRolePermission platformPermission(String roleCode, String permissionCode) {
        PlatformRolePermission permission = new PlatformRolePermission();
        permission.setRoleCode(roleCode);
        permission.setPermissionCode(permissionCode);
        return permission;
    }

    private static BusinessRolePermission businessPermission(String roleCode, String permissionCode) {
        BusinessRolePermission permission = new BusinessRolePermission();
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
