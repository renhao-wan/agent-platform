package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.PermissionCodes;
import io.github.renhaowan.platform.agent.auth.PlatformPermission;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.auth.entity.AppRole;
import io.github.renhaowan.platform.agent.auth.entity.AppRolePermission;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.AppUserRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppRolePermissionMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserRoleMapper;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolDefinitionMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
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
    private final AppRoleMapper roleMapper;
    private final AppRolePermissionMapper rolePermissionMapper;
    private final AppUserRoleMapper userRoleMapper;
    private final ToolDefinitionMapper toolDefinitionMapper;
    private final RbacAuditService auditService;

    @Override
    public Optional<UserPrincipal> loadPrincipal(long uid) {
        AppUser user = userMapper.selectById(uid);
        if (user == null || user.getStatus() == null || user.getStatus() != AppUser.STATUS_ENABLED) {
            return Optional.empty();
        }
        Set<String> roles = rolesOfUser(uid);
        return Optional.of(new UserPrincipal(uid, user.getUsername(), roles, permissionsOfRoles(roles)));
    }

    @Override
    public Set<String> rolesOfUser(long uid) {
        List<AppUserRole> rows = userRoleMapper.selectList(
                new QueryWrapper<AppUserRole>().eq("user_id", uid));
        Set<String> roles = new LinkedHashSet<>();
        for (AppUserRole row : rows) {
            if (row.getRoleCode() != null && !row.getRoleCode().isBlank()) {
                roles.add(row.getRoleCode());
            }
        }
        return roles;
    }

    @Override
    public Set<String> permissionsOfRole(String role) {
        return permissionsOfRoles(role == null || role.isBlank() ? Set.of() : Set.of(role));
    }

    @Override
    public Set<String> permissionsOfRoles(Set<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return Set.of();
        }
        List<AppRolePermission> rows = rolePermissionMapper.selectList(
                new QueryWrapper<AppRolePermission>().in("role_code", roles));
        Set<String> permissions = new LinkedHashSet<>();
        for (AppRolePermission row : rows) {
            if (row.getPermissionCode() != null && !row.getPermissionCode().isBlank()) {
                permissions.add(row.getPermissionCode());
            }
        }
        return permissions;
    }

    @Override
    public List<RoleView> listRoles() {
        List<AppRole> roles = roleMapper.selectList(new QueryWrapper<AppRole>().orderByAsc("code"));
        Map<String, Long> counts = userCounts();
        List<RoleView> views = new ArrayList<>(roles.size());
        for (AppRole role : roles) {
            views.add(new RoleView(role.getCode(), role.getName(), role.getDescription(),
                    role.getBuiltin() != null && role.getBuiltin() == 1,
                    permissionsOfRole(role.getCode()), counts.getOrDefault(role.getCode(), 0L)));
        }
        return views;
    }

    @Override
    @Transactional
    public RoleView createRole(RoleCommand command) {
        String code = strip(command == null ? null : command.code());
        String name = strip(command == null ? null : command.name());
        String description = strip(command == null ? null : command.description());
        if (!ROLE_CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("角色编码只允许字母、数字、下划线和连字符，长度 2-32，且以字母开头");
        }
        if (name.isEmpty() || name.length() > 64) {
            throw new IllegalArgumentException("角色名称不能为空且不超过 64 字符");
        }
        if (roleMapper.selectById(code) != null) {
            throw new IllegalArgumentException("角色已存在：" + code);
        }
        AppRole role = new AppRole();
        role.setCode(code);
        role.setName(name);
        role.setDescription(description);
        role.setBuiltin(0);
        role.setSeeded(1);
        role.setCreatedAt(LocalDateTime.now());
        roleMapper.insert(role);
        auditService.record("role.create", "role", code,
                "新建角色「" + name + "」(" + code + ")", null);
        return new RoleView(code, name, description, false, Set.of(), 0);
    }

    @Override
    @Transactional
    public RoleView updateRole(String code, RoleUpdateCommand command) {
        AppRole role = requireRole(code);
        if (role.getBuiltin() != null && role.getBuiltin() == 1) {
            throw new IllegalArgumentException("内置角色不可修改名称或描述：" + code);
        }
        String name = strip(command == null ? null : command.name());
        String description = strip(command == null ? null : command.description());
        if (name.isEmpty() || name.length() > 64) {
            throw new IllegalArgumentException("角色名称不能为空且不超过 64 字符");
        }
        String before = role.getName() + " / " + role.getDescription();
        role.setName(name);
        role.setDescription(description);
        roleMapper.updateById(role);
        auditService.record("role.update", "role", code,
                "修改角色「" + name + "」(" + code + ")",
                RbacAuditService.diff(before, name + " / " + description));
        return new RoleView(role.getCode(), name, description, false,
                permissionsOfRole(role.getCode()), userCounts().getOrDefault(code, 0L));
    }

    @Override
    @Transactional
    public void deleteRole(String code) {
        AppRole role = requireRole(code);
        if (role.getBuiltin() != null && role.getBuiltin() == 1) {
            throw new IllegalArgumentException("内置角色不可删除：" + code);
        }
        Long assigned = userRoleMapper.selectCount(new QueryWrapper<AppUserRole>().eq("role_code", code));
        if (assigned != null && assigned > 0) {
            throw new IllegalArgumentException("角色仍被 " + assigned + " 个用户使用，不能删除：" + code);
        }
        rolePermissionMapper.delete(new QueryWrapper<AppRolePermission>().eq("role_code", code));
        roleMapper.deleteById(code);
        auditService.record("role.delete", "role", code, "删除角色「" + role.getName() + "」(" + code + ")", null);
    }

    @Override
    @Transactional
    public void replacePermissions(String roleCode, Set<String> permissions) {
        requireRole(roleCode);
        Set<String> before = permissionsOfRole(roleCode);
        Set<String> after = new LinkedHashSet<>();
        if (permissions != null) {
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
        }
        rolePermissionMapper.delete(new QueryWrapper<AppRolePermission>().eq("role_code", roleCode));
        for (String code : after) {
            AppRolePermission row = new AppRolePermission();
            row.setRoleCode(roleCode);
            row.setPermissionCode(code);
            rolePermissionMapper.insert(row);
        }
        auditService.record("role.permissions.update", "role", roleCode,
                "更新角色 " + roleCode + " 的权限", RbacAuditService.diff(before, after));
    }

    @Override
    public PermissionCatalogView permissionCatalog() {
        List<PermissionGroup> groups = new ArrayList<>();
        List<PermissionItem> platform = Arrays.stream(PlatformPermission.values())
                .map(p -> new PermissionItem(p.code(), p.label(), p.description(), "platform", 0, false))
                .toList();
        groups.add(new PermissionGroup("platform", "平台管理", null, platform));

        List<ToolDefinition> tools = toolDefinitionMapper.selectList(
                new QueryWrapper<ToolDefinition>().eq("present", 1));
        Map<String, Map<String, Integer>> bySource = new TreeMap<>();
        Set<String> known = new HashSet<>(PlatformPermission.codes());
        for (ToolDefinition tool : tools) {
            String permission = tool.effectiveRequiredPermission();
            if (permission == null || permission.isBlank()) {
                continue;
            }
            known.add(permission);
            String sourceKey = tool.getSourceKey() == null || tool.getSourceKey().isBlank()
                    ? "unknown" : tool.getSourceKey();
            bySource.computeIfAbsent(sourceKey, k -> new TreeMap<>())
                    .merge(permission, 1, Integer::sum);
        }
        for (Map.Entry<String, Map<String, Integer>> entry : bySource.entrySet()) {
            String sourceKey = entry.getKey();
            List<PermissionItem> items = entry.getValue().entrySet().stream()
                    .map(p -> new PermissionItem(p.getKey(), null, null, "contract", p.getValue(), false))
                    .toList();
            groups.add(new PermissionGroup("source:" + sourceKey,
                    "业务系统 · " + sourceKey, sourceKey, items));
        }

        Set<String> stale = new TreeSet<>();
        for (AppRolePermission row : rolePermissionMapper.selectList(null)) {
            String code = row.getPermissionCode();
            if (code == null || code.isBlank() || PermissionCodes.WILDCARD.equals(code)) {
                continue;
            }
            // 前缀通配（如 booking:*）只要仍能匹配任一在场权限码就是合法授权，否则才算失效
            boolean staleCode = code.endsWith(":*")
                    ? known.stream().noneMatch(knownCode -> PermissionCodes.matches(code, knownCode))
                    : !known.contains(code);
            if (staleCode) {
                stale.add(code);
            }
        }
        if (!stale.isEmpty()) {
            groups.add(new PermissionGroup("stale", "已失效", null, stale.stream()
                    .map(code -> new PermissionItem(code, null, null, "stale", 0, true))
                    .toList()));
        }
        return new PermissionCatalogView(groups);
    }

    private AppRole requireRole(String code) {
        AppRole role = code == null || code.isBlank() ? null : roleMapper.selectById(code);
        if (role == null) {
            throw new IllegalArgumentException("角色不存在：" + code);
        }
        return role;
    }

    private Map<String, Long> userCounts() {
        Map<String, Long> counts = new HashMap<>();
        for (AppUserRole row : userRoleMapper.selectList(null)) {
            if (row.getRoleCode() != null) {
                counts.merge(row.getRoleCode(), 1L, Long::sum);
            }
        }
        return counts;
    }

    private static String strip(String value) {
        return value == null ? "" : value.strip();
    }
}
