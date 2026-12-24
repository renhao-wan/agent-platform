package io.github.renhaowan.platform.agent.auth.impl;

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
import java.util.function.Function;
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
    private final PlatformRoleMapper platformRoleMapper;
    private final BusinessRoleMapper businessRoleMapper;
    private final UserPlatformRoleMapper userPlatformRoleMapper;
    private final UserBusinessRoleMapper userBusinessRoleMapper;
    private final UserIdentityService userIdentityService;
    private final RbacGuard rbacGuard;
    private final RbacAuditService auditService;
    private final UserDeletionService userDeletionService;

    @Override
    public PageResult<UserView> page(PageQuery page, String keyword, String platformRole,
                                     String businessRole, Boolean enabled) {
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
        if (platformRole != null && !platformRole.isBlank()) {
            List<UserPlatformRole> bindings = userPlatformRoleMapper.selectList(
                    new QueryWrapper<UserPlatformRole>().eq("role_code", platformRole.strip()));
            if (bindings.isEmpty()) {
                return PageResult.of(List.of(), 0, page);
            }
            query.in("id", bindings.stream().map(UserPlatformRole::getUserId).distinct().toList());
        }
        if (businessRole != null && !businessRole.isBlank()) {
            List<UserBusinessRole> bindings = userBusinessRoleMapper.selectList(
                    new QueryWrapper<UserBusinessRole>().eq("role_code", businessRole.strip()));
            if (bindings.isEmpty()) {
                return PageResult.of(List.of(), 0, page);
            }
            query.in("id", bindings.stream().map(UserBusinessRole::getUserId).distinct().toList());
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
        List<Long> ids = users.stream().map(AppUser::getId).toList();
        Map<Long, Set<String>> platformByUser = platformRolesOf(ids);
        Map<Long, Set<String>> businessByUser = businessRolesOf(ids);
        Map<String, String> platformNames = platformRoleNames();
        Map<String, String> businessNames = businessRoleNames();
        List<UserView> items = users.stream()
                .map(user -> AppUserAdminService.view(user,
                        platformByUser.getOrDefault(user.getId(), Set.of()), platformNames,
                        businessByUser.getOrDefault(user.getId(), Set.of()), businessNames))
                .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public RoleOptions roleOptions() {
        List<RoleOption> platform = platformRoleMapper.selectList(
                        new QueryWrapper<PlatformRole>().orderByAsc("code"))
                .stream().map(r -> new RoleOption(r.getCode(), r.getName())).toList();
        List<RoleOption> business = businessRoleMapper.selectList(
                        new QueryWrapper<BusinessRole>().orderByAsc("code"))
                .stream().map(r -> new RoleOption(r.getCode(), r.getName())).toList();
        return new RoleOptions(platform, business);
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
        Set<String> platformRoles = normalizePlatformRoles(command.platformRoles());
        Set<String> businessRoles = normalizeBusinessRoles(command.businessRoles());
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
        for (String roleCode : platformRoles) {
            UserPlatformRole row = new UserPlatformRole();
            row.setUserId(user.getId());
            row.setRoleCode(roleCode);
            userPlatformRoleMapper.insert(row);
        }
        for (String roleCode : businessRoles) {
            UserBusinessRole row = new UserBusinessRole();
            row.setUserId(user.getId());
            row.setRoleCode(roleCode);
            userBusinessRoleMapper.insert(row);
        }
        auditService.record("user.create", "user", String.valueOf(user.getId()),
                "创建用户 " + username + "，平台角色 " + platformRoles + "，业务角色 " + businessRoles, null);
        return viewOf(user, platformRoles, businessRoles);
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
        return Optional.of(viewOf(user,
                platformRolesOf(List.of(userId)).getOrDefault(userId, Set.of()),
                businessRolesOf(List.of(userId)).getOrDefault(userId, Set.of())));
    }

    @Override
    @Transactional
    public Optional<UserView> setRoles(long userId, Set<String> platformRoles, Set<String> businessRoles,
                                       long actorUid) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            return Optional.empty();
        }
        Set<String> normalizedPlatform = normalizePlatformRoles(platformRoles);
        Set<String> normalizedBusiness = normalizeBusinessRoles(businessRoles);
        Set<String> beforePlatform = platformRolesOf(List.of(userId)).getOrDefault(userId, Set.of());
        Set<String> beforeBusiness = businessRolesOf(List.of(userId)).getOrDefault(userId, Set.of());
        if (beforePlatform.equals(normalizedPlatform) && beforeBusiness.equals(normalizedBusiness)) {
            return Optional.of(viewOf(user, beforePlatform, beforeBusiness));
        }
        if (userId == actorUid) {
            throw new IllegalArgumentException("不能修改当前登录账号的角色");
        }
        rbacGuard.assertRolesChangeKeepsManager(userId, normalizedPlatform);
        userPlatformRoleMapper.delete(new QueryWrapper<UserPlatformRole>().eq("user_id", userId));
        for (String roleCode : normalizedPlatform) {
            UserPlatformRole row = new UserPlatformRole();
            row.setUserId(userId);
            row.setRoleCode(roleCode);
            userPlatformRoleMapper.insert(row);
        }
        userBusinessRoleMapper.delete(new QueryWrapper<UserBusinessRole>().eq("user_id", userId));
        for (String roleCode : normalizedBusiness) {
            UserBusinessRole row = new UserBusinessRole();
            row.setUserId(userId);
            row.setRoleCode(roleCode);
            userBusinessRoleMapper.insert(row);
        }
        Map<String, Set<String>> before = new LinkedHashMap<>();
        before.put("platformRoles", beforePlatform);
        before.put("businessRoles", beforeBusiness);
        Map<String, Set<String>> after = new LinkedHashMap<>();
        after.put("platformRoles", normalizedPlatform);
        after.put("businessRoles", normalizedBusiness);
        auditService.record("user.roles.update", "user", String.valueOf(userId),
                "修改用户 " + user.getUsername() + " 的角色",
                RbacAuditService.diff(before, after));
        return Optional.of(viewOf(user, normalizedPlatform, normalizedBusiness));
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
        return Optional.of(viewOf(user,
                platformRolesOf(List.of(userId)).getOrDefault(userId, Set.of()),
                businessRolesOf(List.of(userId)).getOrDefault(userId, Set.of())));
    }

    @Override
    public boolean delete(long userId, long actorUid) {
        return userDeletionService.delete(userId, actorUid);
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("密码长度需在 8-128 字符之间");
        }
    }

    private Set<String> normalizePlatformRoles(Set<String> roleCodes) {
        return normalizeRoles(roleCodes, platformRoleMapper::selectById, "平台角色");
    }

    private Set<String> normalizeBusinessRoles(Set<String> roleCodes) {
        return normalizeRoles(roleCodes, businessRoleMapper::selectById, "业务角色");
    }

    private static <T> Set<String> normalizeRoles(Set<String> roleCodes,
                                                   Function<String, T> finder, String label) {
        Set<String> normalized = new LinkedHashSet<>();
        if (roleCodes == null) {
            return normalized;
        }
        for (String roleCode : roleCodes) {
            if (roleCode == null || roleCode.isBlank()) {
                continue;
            }
            String code = roleCode.strip();
            if (finder.apply(code) == null) {
                throw new IllegalArgumentException(label + "不存在：" + code);
            }
            normalized.add(code);
        }
        return normalized;
    }

    private Map<Long, Set<String>> platformRolesOf(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Set<String>> result = new LinkedHashMap<>();
        for (UserPlatformRole row : userPlatformRoleMapper.selectList(
                new QueryWrapper<UserPlatformRole>().in("user_id", userIds))) {
            if (row.getUserId() != null && row.getRoleCode() != null) {
                result.computeIfAbsent(row.getUserId(), k -> new LinkedHashSet<>()).add(row.getRoleCode());
            }
        }
        return result;
    }

    private Map<Long, Set<String>> businessRolesOf(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Set<String>> result = new LinkedHashMap<>();
        for (UserBusinessRole row : userBusinessRoleMapper.selectList(
                new QueryWrapper<UserBusinessRole>().in("user_id", userIds))) {
            if (row.getUserId() != null && row.getRoleCode() != null) {
                result.computeIfAbsent(row.getUserId(), k -> new LinkedHashSet<>()).add(row.getRoleCode());
            }
        }
        return result;
    }

    private Map<String, String> platformRoleNames() {
        Map<String, String> names = new HashMap<>();
        for (PlatformRole role : platformRoleMapper.selectList(new QueryWrapper<PlatformRole>())) {
            if (role.getCode() != null) {
                names.put(role.getCode(), role.getName());
            }
        }
        return names;
    }

    private Map<String, String> businessRoleNames() {
        Map<String, String> names = new HashMap<>();
        for (BusinessRole role : businessRoleMapper.selectList(new QueryWrapper<BusinessRole>())) {
            if (role.getCode() != null) {
                names.put(role.getCode(), role.getName());
            }
        }
        return names;
    }

    private UserView viewOf(AppUser user, Set<String> platformRoles, Set<String> businessRoles) {
        return AppUserAdminService.view(user, platformRoles, platformRoleNames(),
                businessRoles, businessRoleNames());
    }
}
