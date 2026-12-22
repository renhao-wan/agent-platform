package io.github.renhaowan.platform.agent.auth.impl;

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
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.QueryKeywords;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AppUserAdminServiceImpl implements AppUserAdminService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("[A-Za-z0-9._-]{3,32}");
    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final int MAX_PASSWORD_LENGTH = 128;

    private final AppUserMapper userMapper;
    private final AppRoleMapper roleMapper;
    private final AppUserRoleMapper userRoleMapper;
    private final UserIdentityService userIdentityService;
    private final RbacGuard rbacGuard;
    private final RbacAuditService auditService;

    @Override
    public PageResult<UserView> page(PageQuery page, String keyword, String role, Boolean enabled) {
        QueryWrapper<AppUser> query = new QueryWrapper<>();
        String k = QueryKeywords.normalized(keyword);
        if (!k.isEmpty()) {
            String like = QueryKeywords.likePattern(k.toLowerCase());
            Long uid = QueryKeywords.parseId(k);
            query.and(w -> {
                w.apply("LOWER(username) LIKE {0}", like);
                if (uid != null) {
                    w.or().eq("id", uid);
                }
            });
        }
        if (role != null && !role.isBlank()) {
            List<AppUserRole> bindings = userRoleMapper.selectList(
                    new QueryWrapper<AppUserRole>().eq("role_code", role.strip()));
            if (bindings.isEmpty()) {
                return PageResult.of(List.of(), 0, page);
            }
            List<Long> ids = bindings.stream().map(AppUserRole::getUserId).distinct().toList();
            query.in("id", ids);
        }
        if (enabled != null) {
            query.eq("status", enabled ? AppUser.STATUS_ENABLED : 0);
        }
        long total = QueryKeywords.countOf(userMapper.selectCount(query));
        if (total == 0) {
            return PageResult.of(List.of(), 0, page);
        }
        query.orderByAsc("id").last(page.limitClause());
        List<AppUser> users = userMapper.selectList(query);
        Map<Long, Set<String>> rolesByUser = rolesOf(users.stream().map(AppUser::getId).toList());
        Map<String, String> roleNames = roleNames();
        List<UserView> items = users.stream()
                .map(user -> AppUserAdminService.view(user,
                        rolesByUser.getOrDefault(user.getId(), Set.of()), roleNames))
                .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    @Transactional
    public UserView create(CreateCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        String username = command.username() == null ? "" : command.username().strip();
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw new IllegalArgumentException("用户名只允许字母、数字、点、下划线和连字符，长度 3-32");
        }
        String password = command.password();
        validatePassword(password);
        Set<String> roles = requireRoles(command.roles());
        AppUser existing = userMapper.selectOne(new QueryWrapper<AppUser>().eq("username", username));
        if (existing != null) {
            throw new IllegalArgumentException("用户名已存在：" + username);
        }
        AppUser user = new AppUser();
        user.setUsername(username);
        user.setPasswordHash(PasswordHasher.hash(password));
        user.setStatus(AppUser.STATUS_ENABLED);
        user.setCreatedAt(LocalDateTime.now());
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("用户名已存在：" + username);
        }
        userIdentityService.provisionForNewPlatformUser(user.getId(), username);
        for (String roleCode : roles) {
            AppUserRole row = new AppUserRole();
            row.setUserId(user.getId());
            row.setRoleCode(roleCode);
            userRoleMapper.insert(row);
        }
        auditService.record("user.create", "user", String.valueOf(user.getId()),
                "创建用户 " + username + "，角色 " + roles, null);
        return AppUserAdminService.view(user, roles, roleNames());
    }

    @Override
    @Transactional
    public Optional<UserView> setEnabled(long userId, boolean enabled, long actorUid) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            return Optional.empty();
        }
        if (!enabled) {
            if (userId == actorUid) {
                throw new IllegalArgumentException("不能停用当前登录账号");
            }
            rbacGuard.assertDisableKeepsManager(userId);
            user.setStatus(0);
            userMapper.updateById(user);
            auditService.record("user.disable", "user", String.valueOf(userId),
                    "停用用户 " + user.getUsername(), null);
        } else {
            user.setStatus(AppUser.STATUS_ENABLED);
            userMapper.updateById(user);
            auditService.record("user.enable", "user", String.valueOf(userId),
                    "启用用户 " + user.getUsername(), null);
        }
        Set<String> roles = rolesOf(List.of(userId)).getOrDefault(userId, Set.of());
        return Optional.of(AppUserAdminService.view(user, roles, roleNames()));
    }

    @Override
    @Transactional
    public Optional<UserView> setRoles(long userId, Set<String> roles, long actorUid) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            return Optional.empty();
        }
        Set<String> normalized = requireRoles(roles);
        Set<String> before = rolesOf(List.of(userId)).getOrDefault(userId, Set.of());
        if (before.equals(normalized)) {
            return Optional.of(AppUserAdminService.view(user, before, roleNames()));
        }
        if (userId == actorUid) {
            throw new IllegalArgumentException("不能修改当前登录账号的角色");
        }
        rbacGuard.assertRolesChangeKeepsManager(userId, normalized);
        userRoleMapper.delete(new QueryWrapper<AppUserRole>().eq("user_id", userId));
        for (String roleCode : normalized) {
            AppUserRole row = new AppUserRole();
            row.setUserId(userId);
            row.setRoleCode(roleCode);
            userRoleMapper.insert(row);
        }
        auditService.record("user.roles.update", "user", String.valueOf(userId),
                "修改用户 " + user.getUsername() + " 的角色",
                RbacAuditService.diff(before, normalized));
        return Optional.of(AppUserAdminService.view(user, normalized, roleNames()));
    }

    @Override
    @Transactional
    public Optional<UserView> resetPassword(long userId, String password, long actorUid) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            return Optional.empty();
        }
        if (userId == actorUid) {
            throw new IllegalArgumentException("修改本人密码请使用「修改密码」入口");
        }
        validatePassword(password);
        user.setPasswordHash(PasswordHasher.hash(password));
        userMapper.updateById(user);
        auditService.record("user.password.reset", "user", String.valueOf(userId),
                "管理员重置用户 " + user.getUsername() + " 的密码", null);
        Set<String> roles = rolesOf(List.of(userId)).getOrDefault(userId, Set.of());
        return Optional.of(AppUserAdminService.view(user, roles, roleNames()));
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("密码长度需在 8-128 字符之间");
        }
    }

    private Set<String> requireRoles(Set<String> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty()) {
            throw new IllegalArgumentException("至少选择一个角色");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String roleCode : roleCodes) {
            if (roleCode == null || roleCode.isBlank()) {
                continue;
            }
            String code = roleCode.strip();
            AppRole role = roleMapper.selectById(code);
            if (role == null) {
                throw new IllegalArgumentException("角色不存在：" + code);
            }
            normalized.add(code);
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("至少选择一个角色");
        }
        return normalized;
    }

    private Map<Long, Set<String>> rolesOf(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Set<String>> result = new LinkedHashMap<>();
        for (AppUserRole row : userRoleMapper.selectList(
                new QueryWrapper<AppUserRole>().in("user_id", userIds))) {
            if (row.getUserId() != null && row.getRoleCode() != null) {
                result.computeIfAbsent(row.getUserId(), k -> new LinkedHashSet<>()).add(row.getRoleCode());
            }
        }
        return result;
    }

    private Map<String, String> roleNames() {
        Map<String, String> names = new HashMap<>();
        for (AppRole role : roleMapper.selectList(new QueryWrapper<AppRole>())) {
            if (role.getCode() != null) {
                names.put(role.getCode(), role.getName());
            }
        }
        return names;
    }
}
