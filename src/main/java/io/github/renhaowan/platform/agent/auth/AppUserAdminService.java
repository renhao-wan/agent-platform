package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 平台用户管理（管理后台，/admin/users）：列表、创建、启停、改角色。
 * <p>
 * 角色与权限保持单角色模型（app_user.role → app_role.code）；新建用户密码一律 PBKDF2 摘要入库。
 * 安全护栏：不能停用/改角色自己，且至少保留一个启用的 ADMIN（避免把管理台锁死）。
 */
public interface AppUserAdminService {

    record UserView(Long id, String username, String role, String roleName,
                    boolean enabled, LocalDateTime createdAt) {
    }

    record CreateCommand(String username, String password, String role) {
    }

    /** 分页 + 筛选用户：keyword 匹配用户名或用户 ID，role 为角色编码，enabled 为启停状态。 */
    PageResult<UserView> page(PageQuery page, String keyword, String role, Boolean enabled);

    /** 创建启用的平台用户；用户名重复、角色不存在、参数非法抛 IllegalArgumentException。 */
    UserView create(CreateCommand command);

    /** 启停用户；用户不存在返回 empty。 */
    Optional<UserView> setEnabled(long userId, boolean enabled, long actorUid);

    /** 修改角色；用户不存在返回 empty。 */
    Optional<UserView> setRole(long userId, String role, long actorUid);

    static UserView view(AppUser user, String roleName) {
        return new UserView(user.getId(), user.getUsername(), user.getRole(),
                roleName == null || roleName.isBlank() ? user.getRole() : roleName,
                user.getStatus() != null && user.getStatus() == AppUser.STATUS_ENABLED,
                user.getCreatedAt());
    }
}
