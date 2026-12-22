package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 平台用户管理（管理后台，/admin/users）：列表、创建、启停、分配角色（多角色）。
 * <p>用户密码一律 PBKDF2 摘要入库；角色变更与启停写入 RBAC 审计。
 * 安全护栏：不能停用/改角色自己；至少保留一个启用且拥有 admin:rbac（含通配）的用户。
 */
public interface AppUserAdminService {

    record UserView(Long id, String username, Set<String> roles, Set<String> roleNames,
                    boolean enabled, LocalDateTime createdAt) {
    }

    record CreateCommand(String username, String password, Set<String> roles) {
    }

    /** 分页 + 筛选用户：keyword 匹配用户名或用户 ID，role 筛选拥有该角色的用户，enabled 为启停状态。 */
    PageResult<UserView> page(PageQuery page, String keyword, String role, Boolean enabled);

    /** 创建启用的平台用户；用户名重复、角色不存在、参数非法抛 IllegalArgumentException。 */
    UserView create(CreateCommand command);

    /** 启停用户；用户不存在返回 empty。 */
    Optional<UserView> setEnabled(long userId, boolean enabled, long actorUid);

    /** 覆盖式设置用户角色集合；用户不存在返回 empty。 */
    Optional<UserView> setRoles(long userId, Set<String> roles, long actorUid);

    /** 管理员重置他人密码（不能重置自己）；用户不存在返回 empty。 */
    Optional<UserView> resetPassword(long userId, String password, long actorUid);

    static UserView view(AppUser user, Set<String> roles, Map<String, String> roleNames) {
        Set<String> roleCodes = roles == null ? Set.of() : new LinkedHashSet<>(roles);
        Set<String> names = new LinkedHashSet<>();
        for (String code : roleCodes) {
            names.add(roleNames.getOrDefault(code, code));
        }
        return new UserView(user.getId(), user.getUsername(), roleCodes, names,
                user.getStatus() != null && user.getStatus() == AppUser.STATUS_ENABLED,
                user.getCreatedAt());
    }
}
