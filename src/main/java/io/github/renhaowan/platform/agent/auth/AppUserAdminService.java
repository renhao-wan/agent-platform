package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 平台用户管理（管理后台，/admin/users）：列表、创建、启停、分配两类角色、重置密码。
 * <p>平台角色与业务角色分属两个授权域，用户侧分别绑定；两边都允许为空。
 * 安全护栏：不能停用/改角色自己；至少保留一个启用且拥有 admin:rbac 平台权限的用户。
 */
public interface AppUserAdminService {

    record RoleOption(String code, String name) {
    }

    record RoleOptions(List<RoleOption> platformRoles, List<RoleOption> businessRoles) {
    }

    record UserView(Long id, String username,
                    Set<String> platformRoles, Set<String> platformRoleNames,
                    Set<String> businessRoles, Set<String> businessRoleNames,
                    boolean enabled, LocalDateTime createdAt) {
    }

    record CreateCommand(String username, String password,
                         Set<String> platformRoles, Set<String> businessRoles) {
    }

    /** 分页 + 筛选用户：keyword 匹配用户名或用户 ID；平台角色与业务角色分别筛选；enabled 为启停状态。 */
    PageResult<UserView> page(PageQuery page, String keyword, String platformRole, String businessRole,
                              Boolean enabled);

    /** 用户管理页的角色下拉选项，只依赖 admin:users 权限。 */
    RoleOptions roleOptions();

    /** 创建启用的平台用户；用户名重复、角色不存在、参数非法抛 IllegalArgumentException。 */
    UserView create(CreateCommand command);

    /** 启停用户；用户不存在返回 empty。 */
    Optional<UserView> setEnabled(long userId, boolean enabled, long actorUid);

    /** 覆盖式设置用户的平台角色与业务角色；用户不存在返回 empty。 */
    Optional<UserView> setRoles(long userId, Set<String> platformRoles, Set<String> businessRoles,
                                long actorUid);

    /** 管理员重置他人密码（不能重置自己）；用户不存在返回 empty。 */
    Optional<UserView> resetPassword(long userId, String password, long actorUid);

    /**
     * 注销用户：必须先停用；级联清理角色、身份、映射、个人令牌、飞书会话与对话消息。
     * 不能删除自己，且保持至少一个拥有 admin:rbac 平台权限的启用用户；用户不存在返回 false。
     */
    boolean delete(long userId, long actorUid);

    static UserView view(AppUser user, Set<String> platformRoles, Map<String, String> platformNames,
                         Set<String> businessRoles, Map<String, String> businessNames) {
        Set<String> platformCodes = platformRoles == null ? Set.of() : new LinkedHashSet<>(platformRoles);
        Set<String> businessCodes = businessRoles == null ? Set.of() : new LinkedHashSet<>(businessRoles);
        Set<String> platformRoleNames = new LinkedHashSet<>();
        for (String code : platformCodes) {
            platformRoleNames.add(platformNames.getOrDefault(code, code));
        }
        Set<String> businessRoleNames = new LinkedHashSet<>();
        for (String code : businessCodes) {
            businessRoleNames.add(businessNames.getOrDefault(code, code));
        }
        return new UserView(user.getId(), user.getUsername(),
                platformCodes, platformRoleNames, businessCodes, businessRoleNames,
                user.getStatus() != null && user.getStatus() == AppUser.STATUS_ENABLED,
                user.getCreatedAt());
    }
}
