package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 入站身份绑定管理：外部身份（provider + external_user_id）→ 平台用户。
 */
public interface UserIdentityService {

    /** 按外部身份查绑定的平台 uid；未绑定返回 empty。 */
    Optional<Long> findUserId(String provider, String externalUserId);

    /** 已注册的身份提供方列表（含手工绑定能力与展示元数据），供管理端动态渲染。 */
    List<ProviderView> providers();

    /** 平台账号创建后，按各提供方声明自动生成对应身份记录（如本地身份=用户名）。 */
    void provisionForNewPlatformUser(Long userId, String username);

    /** 分页 + 筛选：provider 精确匹配；keyword 匹配渠道、外部用户标识、平台用户 ID 或用户名。 */
    PageResult<IdentityView> page(PageQuery page, String provider, String keyword);

    /**
     * 绑定或改绑外部身份到指定平台用户。
     *
     * @throws IllegalArgumentException 参数非法或平台用户不存在
     */
    IdentityView bind(String provider, String externalUserId, Long userId);

    boolean unbind(String provider, String externalUserId);

    /** 重新解析外部身份的可读名称并写入快照；提供方不支持或解析失败抛 IllegalArgumentException。 */
    IdentityView refreshProfile(String provider, String externalUserId);

    record IdentityView(Long id, String provider, String externalUserId, Long userId,
                        String username, String displayName, String boundVia,
                        LocalDateTime updatedAt) {
    }

    record ProviderView(String provider, String label, boolean manualBinding,
                        String manualBindingDisabledReason, String externalIdHint,
                        boolean autoProvisionedIdentity, boolean displayNameLookup) {
    }
}
