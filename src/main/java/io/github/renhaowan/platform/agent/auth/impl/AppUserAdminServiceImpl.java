package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.AppUserAdminService;
import io.github.renhaowan.platform.agent.auth.AppUserAdminService.UserView;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AppUserAdminServiceImpl implements AppUserAdminService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("[A-Za-z0-9._-]{3,32}");
    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final int MAX_PASSWORD_LENGTH = 128;

    private final AppUserMapper userMapper;
    private final AppRoleMapper roleMapper;
    private final AppUserRoleMapper userRoleMapper;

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
            List<Long> ids = bindings.stream().map(AppUserRole::getUserId).distinct().toList();
            if (ids.isEmpty()) {
                return PageResult.of(List.of(), 0, page);
            }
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
        Map<Long, String> rolesByUser = rolesOf(users.stream().map(AppUser::getId).toList());
        Map<String, String> roleNames = roleNames();
        List<UserView> items = users.stream()
                .map(user -> AppUserAdminService.view(user, rolesByUser.get(user.getId()),
                        roleNames.get(rolesByUser.get(user.getId()))))
                .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public UserView create(CreateCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        String username = command.username() == null ? "" : command.username().strip();
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw new IllegalArgumentException("用户名只允许字母、数字、点、下划线和连字符，长度 3-32");
        }
        String password = command.password();
        if (password == null || password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("密码长度需在 8-128 字符之间");
        }
        AppRole role = requireRole(command.role());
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
        AppUserRole row = new AppUserRole();
        row.setUserId(user.getId());
        row.setRoleCode(role.getCode());
        userRoleMapper.insert(row);
        return AppUserAdminService.view(user, role.getCode(), role.getName());
    }

    @Override
    public Optional<UserView> setEnabled(long userId, boolean enabled, long actorUid) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            return Optional.empty();
        }
        if (!enabled) {
            if (userId == actorUid) {
                throw new IllegalArgumentException("不能停用当前登录账号");
            }
            guardLastEnabledAdmin(user, "停用");
            user.setStatus(0);
            userMapper.updateById(user);
        } else {
            user.setStatus(AppUser.STATUS_ENABLED);
            userMapper.updateById(user);
        }
        String role = firstRoleOf(userId);
        return Optional.of(AppUserAdminService.view(user, role, roleNames().get(role)));
    }

    @Override
    public Optional<UserView> setRole(long userId, String roleCode, long actorUid) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            return Optional.empty();
        }
        AppRole role = requireRole(roleCode);
        String current = firstRoleOf(userId);
        if (role.getCode().equals(current)) {
            return Optional.of(AppUserAdminService.view(user, role.getCode(), role.getName()));
        }
        if (userId == actorUid) {
            throw new IllegalArgumentException("不能修改当前登录账号的角色");
        }
        guardLastEnabledAdmin(user, "变更角色");
        userRoleMapper.delete(new QueryWrapper<AppUserRole>().eq("user_id", userId));
        AppUserRole row = new AppUserRole();
        row.setUserId(userId);
        row.setRoleCode(role.getCode());
        userRoleMapper.insert(row);
        return Optional.of(AppUserAdminService.view(user, role.getCode(), role.getName()));
    }

    private void guardLastEnabledAdmin(AppUser target, String action) {
        boolean isEnabledAdmin = hasRole(target.getId(), AppUser.ROLE_ADMIN)
                && target.getStatus() != null && target.getStatus() == AppUser.STATUS_ENABLED;
        if (!isEnabledAdmin) {
            return;
        }
        List<Long> otherAdminIds = userRoleMapper.selectList(new QueryWrapper<AppUserRole>()
                        .eq("role_code", AppUser.ROLE_ADMIN)).stream()
                .map(AppUserRole::getUserId)
                .filter(id -> id != null && !id.equals(target.getId()))
                .distinct()
                .toList();
        Long otherEnabledAdmins = otherAdminIds.isEmpty() ? 0L : userMapper.selectCount(
                new QueryWrapper<AppUser>().in("id", otherAdminIds).eq("status", AppUser.STATUS_ENABLED));
        if (otherEnabledAdmins == null || otherEnabledAdmins == 0) {
            throw new IllegalArgumentException("至少保留一个启用的管理员账号，不能" + action + "最后一个管理员");
        }
    }

    private boolean hasRole(long userId, String roleCode) {
        Long count = userRoleMapper.selectCount(new QueryWrapper<AppUserRole>()
                .eq("user_id", userId).eq("role_code", roleCode));
        return count != null && count > 0;
    }

    private String firstRoleOf(long userId) {
        for (AppUserRole row : userRoleMapper.selectList(
                new QueryWrapper<AppUserRole>().eq("user_id", userId))) {
            if (row.getRoleCode() != null && !row.getRoleCode().isBlank()) {
                return row.getRoleCode();
            }
        }
        return null;
    }

    private Map<Long, String> rolesOf(List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> roles = new LinkedHashMap<>();
        for (AppUserRole row : userRoleMapper.selectList(
                new QueryWrapper<AppUserRole>().in("user_id", userIds))) {
            if (row.getUserId() != null && row.getRoleCode() != null
                    && !row.getRoleCode().isBlank()) {
                roles.putIfAbsent(row.getUserId(), row.getRoleCode());
            }
        }
        return roles;
    }

    private AppRole requireRole(String roleCode) {
        String code = roleCode == null ? "" : roleCode.strip();
        if (code.isEmpty()) {
            throw new IllegalArgumentException("角色不能为空");
        }
        AppRole role = roleMapper.selectById(code);
        if (role == null) {
            throw new IllegalArgumentException("角色不存在：" + code);
        }
        return role;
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
