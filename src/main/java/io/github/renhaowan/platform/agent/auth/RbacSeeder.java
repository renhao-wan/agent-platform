package io.github.renhaowan.platform.agent.auth;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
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
import java.util.LinkedHashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 启动时补齐两套内置角色与默认权限，并为种子用户绑定初始角色。
 * <p>平台域：ADMIN（平台权限 *）；业务域：BUSINESS_ADMIN（业务权限 *）。
 * 每域只内置一个管理员角色，其他角色由管理员按需创建。
 * seeded 标记保证管理员改过默认权限后重启不覆盖。
 */
@Slf4j
@Component
@Order(0)
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "platform.rbac", name = "seed-on-startup",
        havingValue = "true", matchIfMissing = true)
public class RbacSeeder implements ApplicationRunner {

    private final PlatformRoleMapper platformRoleMapper;
    private final BusinessRoleMapper businessRoleMapper;
    private final UserPlatformRoleMapper userPlatformRoleMapper;
    private final UserBusinessRoleMapper userBusinessRoleMapper;
    private final RbacService rbacService;
    private final AppUserMapper userMapper;

    @Override
    public void run(ApplicationArguments args) {
        seedPlatformRole(AppUser.ROLE_ADMIN, "管理员", "平台管理端权限", List.of(RbacService.WILDCARD));
        seedBusinessRole(AppUser.ROLE_BUSINESS_ADMIN, "业务管理员", "拥有全部业务工具权限",
                List.of(RbacService.WILDCARD));
        bindInitialPlatformRole("admin", AppUser.ROLE_ADMIN);
        bindInitialBusinessRole("admin", AppUser.ROLE_BUSINESS_ADMIN);
    }

    private void seedPlatformRole(String code, String name, String description, List<String> defaults) {
        PlatformRole role = platformRoleMapper.selectById(code);
        if (role == null) {
            role = new PlatformRole();
            role.setCode(code);
            role.setName(name);
            role.setDescription(description);
            role.setBuiltin(1);
            role.setSeeded(0);
            platformRoleMapper.insert(role);
        }
        if (role.getSeeded() != null && role.getSeeded() == 1) {
            return;
        }
        rbacService.replacePlatformPermissions(code, new LinkedHashSet<>(defaults));
        PlatformRole seeded = new PlatformRole();
        seeded.setCode(code);
        seeded.setSeeded(1);
        platformRoleMapper.updateById(seeded);
        log.info("初始化平台角色 {} 的默认权限 {}", code, defaults);
    }

    private void seedBusinessRole(String code, String name, String description, List<String> defaults) {
        BusinessRole role = businessRoleMapper.selectById(code);
        if (role == null) {
            role = new BusinessRole();
            role.setCode(code);
            role.setName(name);
            role.setDescription(description);
            role.setBuiltin(1);
            role.setSeeded(0);
            businessRoleMapper.insert(role);
        }
        if (role.getSeeded() != null && role.getSeeded() == 1) {
            return;
        }
        rbacService.replaceBusinessPermissions(code, new LinkedHashSet<>(defaults));
        BusinessRole seeded = new BusinessRole();
        seeded.setCode(code);
        seeded.setSeeded(1);
        businessRoleMapper.updateById(seeded);
        log.info("初始化业务角色 {} 的默认权限 {}", code, defaults);
    }

    private void bindInitialPlatformRole(String username, String roleCode) {
        AppUser user = userMapper.selectOne(new QueryWrapper<AppUser>().eq("username", username));
        if (user == null) {
            return;
        }
        Long existing = userPlatformRoleMapper.selectCount(
                new QueryWrapper<UserPlatformRole>().eq("user_id", user.getId()));
        if (existing != null && existing > 0) {
            return;
        }
        UserPlatformRole row = new UserPlatformRole();
        row.setUserId(user.getId());
        row.setRoleCode(roleCode);
        userPlatformRoleMapper.insert(row);
        log.info("初始化用户 {} 的平台角色 {}", username, roleCode);
    }

    private void bindInitialBusinessRole(String username, String roleCode) {
        AppUser user = userMapper.selectOne(new QueryWrapper<AppUser>().eq("username", username));
        if (user == null) {
            return;
        }
        Long existing = userBusinessRoleMapper.selectCount(
                new QueryWrapper<UserBusinessRole>().eq("user_id", user.getId()));
        if (existing != null && existing > 0) {
            return;
        }
        UserBusinessRole row = new UserBusinessRole();
        row.setUserId(user.getId());
        row.setRoleCode(roleCode);
        userBusinessRoleMapper.insert(row);
        log.info("初始化用户 {} 的业务角色 {}", username, roleCode);
    }
}
