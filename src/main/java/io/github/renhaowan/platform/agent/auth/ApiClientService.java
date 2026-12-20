package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.agent.auth.entity.ApiClient;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 调用方隔离：谁在调用平台（控制台 / 飞书 / 外部 API 客户端）。
 * <p>
 * 调用方标识写进 JWT 的 cid claim，随会话与用量落库。它是调用方身份，不是可变授权状态——
 * 角色与权限仍每请求回库加载（决策 10 / 11）。
 */
public interface ApiClientService {

    String CONSOLE_CLIENT_ID = "console";

    Optional<ApiClient> findEnabled(String clientId);

    /** 常量时间比对 clientId + secret；不存在、停用或未设置密钥均返回 false。 */
    boolean authenticate(String clientId, String clientSecret);

    /** 新建调用方并生成随机密钥（明文只在此返回一次）。 */
    CreatedClient create(String clientId, String name);

    /** 分页 + 筛选调用方：keyword 匹配调用方标识或名称，enabled 为启停状态。 */
    PageResult<ClientView> page(PageQuery page, String keyword, Boolean enabled);

    /** 启停调用方；客户端不存在返回 false，停用 {@code console} 抛 IllegalArgumentException。 */
    boolean setEnabled(String clientId, boolean enabled);

    record ClientView(String clientId, String name, boolean enabled, boolean secretConfigured,
                      LocalDateTime createdAt) {
    }

    record CreatedClient(ClientView client, String secret) {
    }
}
