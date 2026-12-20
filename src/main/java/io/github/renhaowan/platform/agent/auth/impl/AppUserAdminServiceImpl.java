package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.AppUserAdminService;
import io.github.renhaowan.platform.agent.auth.AppUserAdminService.UserView;
import io.github.renhaowan.platform.agent.auth.entity.AppRole;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.QueryKeywords;
import java.time.LocalDateTime;
import java.util.HashMap;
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
            query.eq("role", role.strip());
        }
        if (enabled != null) {
            query.eq("status", enabled ? AppUser.STATUS_ENABLED : 0);
        }
        long total = QueryKeywords.countOf(userMapper.selectCount(query));
        if (total == 0) {
            return PageResult.of(List.of(), 0, page);
        }
        query.orderByAsc("id").last(page.limitClause());
        Map<String, String> roleNames = roleNames();
        List<UserView> items = userMapper.selectList(query).stream()
                .map(user -> AppUserAdminService.view(user, roleNames.get(user.getRole())))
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
        user.setRole(role.getCode());
        user.setStatus(AppUser.STATUS_ENABLED);
        user.setCreatedAt(LocalDateTime.now());
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("用户名已存在：" + username);
        }
        return AppUserAdminService.view(user, role.getName());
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
        return Optional.of(AppUserAdminService.view(user, roleNames().get(user.getRole())));
    }

    @Override
    public Optional<UserView> setRole(long userId, String roleCode, long actorUid) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            return Optional.empty();
        }
        AppRole role = requireRole(roleCode);
        if (role.getCode().equals(user.getRole())) {
            return Optional.of(AppUserAdminService.view(user, role.getName()));
        }
        if (userId == actorUid) {
            throw new IllegalArgumentException("不能修改当前登录账号的角色");
        }
        guardLastEnabledAdmin(user, "变更角色");
        user.setRole(role.getCode());
        userMapper.updateById(user);
        return Optional.of(AppUserAdminService.view(user, role.getName()));
    }

    private void guardLastEnabledAdmin(AppUser target, String action) {
        boolean isEnabledAdmin = AppUser.ROLE_ADMIN.equals(target.getRole())
                && target.getStatus() != null && target.getStatus() == AppUser.STATUS_ENABLED;
        if (!isEnabledAdmin) {
            return;
        }
        Long otherEnabledAdmins = userMapper.selectCount(new QueryWrapper<AppUser>()
                .eq("role", AppUser.ROLE_ADMIN)
                .eq("status", AppUser.STATUS_ENABLED)
                .ne("id", target.getId()));
        if (otherEnabledAdmins == null || otherEnabledAdmins == 0) {
            throw new IllegalArgumentException("至少保留一个启用的管理员账号，不能" + action + "最后一个管理员");
        }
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
