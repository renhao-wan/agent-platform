package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 入站身份绑定管理：外部身份（provider + external_user_id）→ 平台用户。
 */
public interface UserIdentityService {

    /** 按外部身份查绑定的平台 uid；未绑定返回 empty。 */
    Optional<Long> findUserId(String provider, String externalUserId);

    /** 分页 + 筛选：provider 精确匹配；keyword 匹配渠道、外部用户标识、平台用户 ID 或用户名。 */
    PageResult<IdentityView> page(PageQuery page, String provider, String keyword);

    /**
     * 绑定或改绑外部身份到指定平台用户。
     *
     * @throws IllegalArgumentException 参数非法或平台用户不存在
     */
    IdentityView bind(String provider, String externalUserId, Long userId);

    boolean unbind(String provider, String externalUserId);

    record IdentityView(Long id, String provider, String externalUserId, Long userId,
                        LocalDateTime updatedAt) {
    }
}
