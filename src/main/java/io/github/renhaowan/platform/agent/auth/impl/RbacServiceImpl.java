package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.PermissionCodes;
import io.github.renhaowan.platform.agent.auth.PlatformPermission;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.BusinessRole;
import io.github.renhaowan.platform.agent.auth.entity.BusinessRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.PlatformRole;
import io.github.renhaowan.platform.agent.auth.entity.PlatformRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.UserBusinessRole;
import io.github.renhaowan.platform.agent.auth.entity.UserPlatformRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.BusinessRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.BusinessRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.PlatformRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.PlatformRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserBusinessRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserPlatformRoleMapper;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolDefinitionMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RbacServiceImpl implements RbacService {

    private static final Pattern ROLE_CODE = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{1,31}");

    private final AppUserMapper userMapper;
    private final PlatformRoleMapper platformRoleMapper;
    private final PlatformRolePermissionMapper platformRolePermissionMapper;
    private final UserPlatformRoleMapper userPlatformRoleMapper;
    private final BusinessRoleMapper businessRoleMapper;
    private final BusinessRolePermissionMapper businessRolePermissionMapper;
    private final UserBusinessRoleMapper userBusinessRoleMapper;
    private final ToolDefinitionMapper toolDefinitionMapper;
    private final RbacAuditService auditService;

    @Override
    public Optional<UserPrincipal> loadPrincipal(long uid) {
        AppUser user = userMapper.selectById(uid);
        if (user == null || user.getStatus() == null || user.getStatus() != AppUser.STATUS_ENABLED) {
            return Optional.empty();
        }
        Set<String> platformRoles = platformRolesOfUser(uid);
        Set<String> businessRoles = businessRolesOfUser(uid);
        return Optional.of(new UserPrincipal(uid, user.getUsername(),
                platformRoles, businessRoles,
                platformPermissionsOfRoles(platformRoles),
                businessPermissionsOfRoles(businessRoles)));
    }

    @Override
    public Set<String> platformRolesOfUser(long uid) {
        List<UserPlatformRole> rows = userPlatformRoleMapper.selectList(
                new QueryWrapper<UserPlatformRole>().eq("user_id", uid));
        Set<String> roles = new LinkedHashSet<>();
        for (UserPlatformRole row : rows) {
            if (row.getRoleCode() != null && !row.getRoleCode().isBlank()) {
                roles.add(row.getRoleCode());
            }
        }
        return roles;
    }

    @Override
    public Set<String> businessRolesOfUser(long uid) {
        List<UserBusinessRole> rows = userBusinessRoleMapper.selectList(
                new QueryWrapper<UserBusinessRole>().eq("user_id", uid));
        Set<String> roles = new LinkedHashSet<>();
        for (UserBusinessRole row : rows) {
            if (row.getRoleCode() != null && !row.getRoleCode().isBlank()) {
                roles.add(row.getRoleCode());
            }
        }
        return roles;
    }

    @Override
    public Set<String> platformPermissionsOfRoles(Set<String> roles) {
        return permissionsOfRoles(roles, true);
    }

    @Override
    public Set<String> businessPermissionsOfRoles(Set<String> roles) {
        return permissionsOfRoles(roles, false);
    }

    private Set<String> permissionsOfRoles(Set<String> roles, boolean platform) {
        if (roles == null || roles.isEmpty()) {
            return Set.of();
        }
        Set<String> permissions = new LinkedHashSet<>();
        if (platform) {
            for (PlatformRolePermission row : platformRolePermissionMapper.selectList(
                    new QueryWrapper<PlatformRolePermission>().in("role_code", roles))) {
                addPermission(permissions, row.getPermissionCode());
            }
        } else {
            for (BusinessRolePermission row : businessRolePermissionMapper.selectList(
                    new QueryWrapper<BusinessRolePermission>().in("role_code", roles))) {
                addPermission(permissions, row.getPermissionCode());
            }
        }
        return permissions;
    }

    @Override
    public List<RoleView> listPlatformRoles() {
        List<PlatformRole> roles = platformRoleMapper.selectList(
                new QueryWrapper<PlatformRole>().orderByAsc("code"));
        Map<String, Set<String>> permissions = platformPermissionsByRole();
        Map<String, Long> counts = userCounts(userPlatformRoleMapper.selectList(null),
                UserPlatformRole::getRoleCode);
        List<RoleView> views = new ArrayList<>(roles.size());
        for (PlatformRole role : roles) {
            views.add(new RoleView(role.getCode(), role.getName(), role.getDescription(),
                    isTrue(role.getBuiltin()), permissions.getOrDefault(role.getCode(), Set.of()),
                    counts.getOrDefault(role.getCode(), 0L)));
        }
        return views;
    }

    @Override
    @Transactional
    public RoleView createPlatformRole(RoleCommand command) {
        String code = validateRoleCommand(command);
        PlatformRole role = new PlatformRole();
        role.setCode(code);
        role.setName(command.name().strip());
        role.setDescription(strip(command.description()));
        role.setBuiltin(0);
        role.setSeeded(1);
        role.setCreatedAt(LocalDateTime.now());
        platformRoleMapper.insert(role);
        auditService.record("platform-role.create", "platform-role", code,
                "新建平台角色「" + role.getName() + "」(" + code + ")", null);
        return new RoleView(code, role.getName(), role.getDescription(), false, Set.of(), 0);
    }

    @Override
    @Transactional
    public RoleView updatePlatformRole(String code, RoleUpdateCommand command) {
        PlatformRole role = requirePlatformRole(code);
        if (isTrue(role.getBuiltin())) {
            throw new IllegalArgumentException("内置角色不可修改名称或描述：" + code);
        }
        String name = requireRoleName(command == null ? null : command.name());
        String description = strip(command == null ? null : command.description());
        String before = role.getName() + " / " + role.getDescription();
        role.setName(name);
        role.setDescription(description);
        platformRoleMapper.updateById(role);
        auditService.record("platform-role.update", "platform-role", code,
                "修改平台角色「" + name + "」(" + code + ")",
                RbacAuditService.diff(before, name + " / " + description));
        return new RoleView(role.getCode(), name, description, false,
                platformPermissionsOfRole(code), userCountsByPlatformRole(code));
    }

    @Override
    @Transactional
    public void deletePlatformRole(String code) {
        PlatformRole role = requirePlatformRole(code);
        if (isTrue(role.getBuiltin())) {
            throw new IllegalArgumentException("内置角色不可删除：" + code);
        }
        Long assigned = userPlatformRoleMapper.selectCount(
                new QueryWrapper<UserPlatformRole>().eq("role_code", code));
        if (assigned != null && assigned > 0) {
            throw new IllegalArgumentException("角色仍被 " + assigned + " 个用户使用，不能删除：" + code);
        }
        platformRolePermissionMapper.delete(new QueryWrapper<PlatformRolePermission>().eq("role_code", code));
        platformRoleMapper.deleteById(code);
        auditService.record("platform-role.delete", "platform-role", code,
                "删除平台角色「" + role.getName() + "」(" + code + ")", null);
    }

    @Override
    @Transactional
    public void replacePlatformPermissions(String roleCode, Set<String> permissions) {
        requirePlatformRole(roleCode);
        Set<String> before = platformPermissionsOfRole(roleCode);
        Set<String> after = normalizePlatformPermissions(permissions);
        platformRolePermissionMapper.delete(new QueryWrapper<PlatformRolePermission>().eq("role_code", roleCode));
        for (String code : after) {
            PlatformRolePermission row = new PlatformRolePermission();
            row.setRoleCode(roleCode);
            row.setPermissionCode(code);
            platformRolePermissionMapper.insert(row);
        }
        auditService.record("platform-role.permissions.update", "platform-role", roleCode,
                "更新平台角色 " + roleCode + " 的权限", RbacAuditService.diff(before, after));
    }

    @Override
    public PermissionCatalogView platformPermissionCatalog() {
        List<PermissionItem> platform = Arrays.stream(PlatformPermission.values())
                .map(p -> new PermissionItem(p.code(), p.label(), p.description(), "platform", 0, false))
                .toList();
        List<PermissionGroup> groups = new ArrayList<>();
        groups.add(new PermissionGroup("platform", "平台管理", null, platform));
        Set<String> stale = stalePlatformCodes();
        if (!stale.isEmpty()) {
            groups.add(new PermissionGroup("stale", "已失效", null, stale.stream()
                    .map(code -> new PermissionItem(code, null, null, "stale", 0, true))
                    .toList()));
        }
        return new PermissionCatalogView(groups);
    }

    @Override
    public List<RoleView> listBusinessRoles() {
        List<BusinessRole> roles = businessRoleMapper.selectList(
                new QueryWrapper<BusinessRole>().orderByAsc("code"));
        Map<String, Set<String>> permissions = businessPermissionsByRole();
        Map<String, Long> counts = userCounts(userBusinessRoleMapper.selectList(null),
                UserBusinessRole::getRoleCode);
        List<RoleView> views = new ArrayList<>(roles.size());
        for (BusinessRole role : roles) {
            views.add(new RoleView(role.getCode(), role.getName(), role.getDescription(),
                    isTrue(role.getBuiltin()), permissions.getOrDefault(role.getCode(), Set.of()),
                    counts.getOrDefault(role.getCode(), 0L)));
        }
        return views;
    }

    @Override
    @Transactional
    public RoleView createBusinessRole(RoleCommand command) {
        String code = validateRoleCommand(command);
        BusinessRole role = new BusinessRole();
        role.setCode(code);
        role.setName(command.name().strip());
        role.setDescription(strip(command.description()));
        role.setBuiltin(0);
        role.setSeeded(1);
        role.setCreatedAt(LocalDateTime.now());
        businessRoleMapper.insert(role);
        auditService.record("business-role.create", "business-role", code,
                "新建业务角色「" + role.getName() + "」(" + code + ")", null);
        return new RoleView(code, role.getName(), role.getDescription(), false, Set.of(), 0);
    }

    @Override
    @Transactional
    public RoleView updateBusinessRole(String code, RoleUpdateCommand command) {
        BusinessRole role = requireBusinessRole(code);
        if (isTrue(role.getBuiltin())) {
            throw new IllegalArgumentException("内置角色不可修改名称或描述：" + code);
        }
        String name = requireRoleName(command == null ? null : command.name());
        String description = strip(command == null ? null : command.description());
        String before = role.getName() + " / " + role.getDescription();
        role.setName(name);
        role.setDescription(description);
        businessRoleMapper.updateById(role);
        auditService.record("business-role.update", "business-role", code,
                "修改业务角色「" + name + "」(" + code + ")",
                RbacAuditService.diff(before, name + " / " + description));
        return new RoleView(role.getCode(), name, description, false,
                businessPermissionsOfRole(code), userCountsByBusinessRole(code));
    }

    @Override
    @Transactional
    public void deleteBusinessRole(String code) {
        BusinessRole role = requireBusinessRole(code);
        if (isTrue(role.getBuiltin())) {
            throw new IllegalArgumentException("内置角色不可删除：" + code);
        }
        Long assigned = userBusinessRoleMapper.selectCount(
                new QueryWrapper<UserBusinessRole>().eq("role_code", code));
        if (assigned != null && assigned > 0) {
            throw new IllegalArgumentException("角色仍被 " + assigned + " 个用户使用，不能删除：" + code);
        }
        businessRolePermissionMapper.delete(new QueryWrapper<BusinessRolePermission>().eq("role_code", code));
        businessRoleMapper.deleteById(code);
        auditService.record("business-role.delete", "business-role", code,
                "删除业务角色「" + role.getName() + "」(" + code + ")", null);
    }

    @Override
    @Transactional
    public void replaceBusinessPermissions(String roleCode, Set<String> permissions) {
        requireBusinessRole(roleCode);
        Set<String> before = businessPermissionsOfRole(roleCode);
        Set<String> after = normalizeBusinessPermissions(permissions);
        businessRolePermissionMapper.delete(
                new QueryWrapper<BusinessRolePermission>().eq("role_code", roleCode));
        for (String code : after) {
            BusinessRolePermission row = new BusinessRolePermission();
            row.setRoleCode(roleCode);
            row.setPermissionCode(code);
            businessRolePermissionMapper.insert(row);
        }
        auditService.record("business-role.permissions.update", "business-role", roleCode,
                "更新业务角色 " + roleCode + " 的工具权限", RbacAuditService.diff(before, after));
    }

    @Override
    public PermissionCatalogView businessPermissionCatalog() {
        List<ToolDefinition> tools = toolDefinitionMapper.selectList(
                new QueryWrapper<ToolDefinition>().eq("present", 1));
        Map<String, Map<String, PermissionStats>> bySource = new TreeMap<>();
        Set<String> known = new HashSet<>();
        for (ToolDefinition tool : tools) {
            String permission = tool.effectiveRequiredPermission();
            if (permission == null || permission.isBlank()) {
                continue;
            }
            known.add(permission);
            String sourceKey = tool.getSourceKey() == null || tool.getSourceKey().isBlank()
                    ? "unknown" : tool.getSourceKey();
            PermissionStats stats = bySource.computeIfAbsent(sourceKey, k -> new TreeMap<>())
                    .computeIfAbsent(permission, k -> new PermissionStats());
            stats.tools++;
            String origin = tool.effectivePermissionOrigin();
            if ("manual".equals(origin)) {
                stats.manual = true;
            } else if ("retained".equals(origin)) {
                stats.retained = true;
            } else {
                stats.contract = true;
            }
        }
        List<PermissionGroup> groups = new ArrayList<>();
        for (Map.Entry<String, Map<String, PermissionStats>> entry : bySource.entrySet()) {
            String sourceKey = entry.getKey();
            List<PermissionItem> items = entry.getValue().entrySet().stream()
                    .map(p -> new PermissionItem(p.getKey(), null, null,
                            permissionOrigin(p.getValue()), p.getValue().tools, false))
                    .toList();
            groups.add(new PermissionGroup("source:" + sourceKey,
                    "业务系统 · " + sourceKey, sourceKey, items));
        }
        Set<String> stale = staleBusinessCodes(known);
        if (!stale.isEmpty()) {
            groups.add(new PermissionGroup("stale", "已失效", null, stale.stream()
                    .map(code -> new PermissionItem(code, null, null, "stale", 0, true))
                    .toList()));
        }
        return new PermissionCatalogView(groups);
    }

    private static String permissionOrigin(PermissionStats stats) {
        if (stats.manual && (stats.contract || stats.retained)) {
            return "mixed";
        }
        if (stats.manual) {
            return "manual";
        }
        if (stats.retained && stats.contract) {
            return "mixed";
        }
        if (stats.retained) {
            return "retained";
        }
        return "contract";
    }

    private String validateRoleCommand(RoleCommand command) {
        String code = strip(command == null ? null : command.code());
        if (!ROLE_CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("角色编码只允许字母、数字、下划线和连字符，长度 2-32，且以字母开头");
        }
        requireRoleName(command == null ? null : command.name());
        if (platformRoleMapper.selectById(code) != null || businessRoleMapper.selectById(code) != null) {
            throw new IllegalArgumentException("角色已存在：" + code);
        }
        return code;
    }

    private static String requireRoleName(String value) {
        String name = strip(value);
        if (name.isEmpty() || name.length() > 64) {
            throw new IllegalArgumentException("角色名称不能为空且不超过 64 字符");
        }
        return name;
    }

    private PlatformRole requirePlatformRole(String code) {
        PlatformRole role = code == null || code.isBlank() ? null : platformRoleMapper.selectById(code);
        if (role == null) {
            throw new IllegalArgumentException("角色不存在：" + code);
        }
        return role;
    }

    private BusinessRole requireBusinessRole(String code) {
        BusinessRole role = code == null || code.isBlank() ? null : businessRoleMapper.selectById(code);
        if (role == null) {
            throw new IllegalArgumentException("角色不存在：" + code);
        }
        return role;
    }

    private Set<String> platformPermissionsOfRole(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return Set.of();
        }
        Set<String> permissions = new LinkedHashSet<>();
        for (PlatformRolePermission row : platformRolePermissionMapper.selectList(
                new QueryWrapper<PlatformRolePermission>().eq("role_code", roleCode))) {
            addPermission(permissions, row.getPermissionCode());
        }
        return permissions;
    }

    private Set<String> businessPermissionsOfRole(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return Set.of();
        }
        Set<String> permissions = new LinkedHashSet<>();
        for (BusinessRolePermission row : businessRolePermissionMapper.selectList(
                new QueryWrapper<BusinessRolePermission>().eq("role_code", roleCode))) {
            addPermission(permissions, row.getPermissionCode());
        }
        return permissions;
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

    private Map<String, Set<String>> businessPermissionsByRole() {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        for (BusinessRolePermission row : businessRolePermissionMapper.selectList(null)) {
            if (row.getRoleCode() != null && row.getPermissionCode() != null) {
                result.computeIfAbsent(row.getRoleCode(), k -> new LinkedHashSet<>())
                        .add(row.getPermissionCode());
            }
        }
        return result;
    }

    private static <T> Map<String, Long> userCounts(List<T> rows, java.util.function.Function<T, String> roleCode) {
        Map<String, Long> counts = new HashMap<>();
        for (T row : rows) {
            String code = roleCode.apply(row);
            if (code != null) {
                counts.merge(code, 1L, Long::sum);
            }
        }
        return counts;
    }

    private long userCountsByPlatformRole(String code) {
        Long count = userPlatformRoleMapper.selectCount(
                new QueryWrapper<UserPlatformRole>().eq("role_code", code));
        return count == null ? 0L : count;
    }

    private long userCountsByBusinessRole(String code) {
        Long count = userBusinessRoleMapper.selectCount(
                new QueryWrapper<UserBusinessRole>().eq("role_code", code));
        return count == null ? 0L : count;
    }

    private static Set<String> normalizePlatformPermissions(Set<String> permissions) {
        Set<String> after = new LinkedHashSet<>();
        if (permissions == null) {
            return after;
        }
        for (String permission : permissions) {
            if (permission == null) {
                continue;
            }
            String code = permission.strip();
            if (code.isEmpty()) {
                continue;
            }
            if (!isValidPlatformGrant(code)) {
                throw new IllegalArgumentException("平台权限码未登记或不合法：" + code);
            }
            after.add(code);
        }
        return after;
    }

    private static Set<String> normalizeBusinessPermissions(Set<String> permissions) {
        Set<String> after = new LinkedHashSet<>();
        if (permissions == null) {
            return after;
        }
        for (String permission : permissions) {
            if (permission == null) {
                continue;
            }
            String code = permission.strip();
            if (code.isEmpty()) {
                continue;
            }
            if (!PermissionCodes.isValidPermission(code)) {
                throw new IllegalArgumentException("权限码格式不合法：" + code);
            }
            after.add(code);
        }
        return after;
    }

    private static boolean isValidPlatformGrant(String code) {
        if (!PermissionCodes.isValidPermission(code)) {
            return false;
        }
        if (WILDCARD.equals(code)) {
            return true;
        }
        if (code.endsWith(":*")) {
            return PlatformPermission.codes().stream().anyMatch(c -> PermissionCodes.matches(code, c));
        }
        return PlatformPermission.of(code).isPresent();
    }

    private Set<String> stalePlatformCodes() {
        Set<String> known = PlatformPermission.codes();
        Set<String> stale = new TreeSet<>();
        for (PlatformRolePermission row : platformRolePermissionMapper.selectList(null)) {
            addStale(stale, known, row.getPermissionCode());
        }
        return stale;
    }

    private Set<String> staleBusinessCodes(Set<String> known) {
        Set<String> stale = new TreeSet<>();
        for (BusinessRolePermission row : businessRolePermissionMapper.selectList(null)) {
            addStale(stale, known, row.getPermissionCode());
        }
        return stale;
    }

    private static void addStale(Set<String> stale, Set<String> known, String code) {
        if (code == null || code.isBlank() || WILDCARD.equals(code)) {
            return;
        }
        boolean staleCode = code.endsWith(":*")
                ? known.stream().noneMatch(knownCode -> PermissionCodes.matches(code, knownCode))
                : !known.contains(code);
        if (staleCode) {
            stale.add(code);
        }
    }

    private static void addPermission(Set<String> target, String code) {
        if (code != null && !code.isBlank()) {
            target.add(code);
        }
    }

    private static boolean isTrue(Integer value) {
        return value != null && value == 1;
    }

    private static String strip(String value) {
        return value == null ? "" : value.strip();
    }

    private static final class PermissionStats {
        private int tools;
        private boolean contract;
        private boolean manual;
        private boolean retained;
    }
}
