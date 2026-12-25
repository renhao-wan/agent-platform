package io.github.renhaowan.platform.agent.auth;

import io.github.renhaowan.platform.agent.auth.entity.ApiClient;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 调用方管理：谁在调用平台（管理后台 / 飞书机器人 / 第三方系统统一管理）。
 * <p>
 * 每个调用方配置一种认证方式，平台按认证方式走对应认证路径；调用方标识写进 JWT 的 cid
 * claim，随会话与用量落库。它是调用方身份，不是可变授权状态——
 * 角色与权限仍每请求回库加载（决策 10 / 11）。
 */
public interface ApiClientService {

    String CONSOLE_CLIENT_ID = "console";
    String FEISHU_CLIENT_ID = "feishu";

    String AUTH_ACCOUNT_SESSION = "account-session";
    String AUTH_FEISHU_EVENT = "feishu-event";
    String AUTH_CLIENT_SECRET = "client-secret";

    Optional<ApiClient> findEnabled(String clientId);

    /**
     * 对话领域前置校验：调用方必须存在且启用，否则抛 {@link CallerDisabledException}（对外 503 服务暂不可用）。
     * 只拦截对话轮次与确认，不影响登录、管理接口与角色权限。
     */
    void requireEnabled(String clientId);

    /** 仅 client-secret 认证方式：常量时间比对 clientId + secret；调用方已停用抛 {@link CallerDisabledException}。 */
    boolean authenticate(String clientId, String clientSecret);

    /** 新建使用调用方密钥认证的调用方，并生成随机密钥（明文只在此返回一次）。 */
    CreatedClient create(String clientId, String name);

    /** 分页 + 筛选调用方：keyword 匹配调用方标识或名称，enabled 为启停状态。 */
    PageResult<ClientView> page(PageQuery page, String keyword, Boolean enabled);

    /** 启停调用方（所有调用方一视同仁，与认证方式和角色无关）；不存在返回 false；启停变更写审计。 */
    boolean setEnabled(String clientId, boolean enabled);

    /**
     * 删除调用方记录：必须先停用，且平台内置调用方（种子维护、不可重建）不允许删除。
     * 不存在返回 false；历史会话与用量保留，仅由保留期清理。
     */
    boolean delete(String clientId);

    record ClientView(String clientId, String name, String authType, String authTypeLabel,
                      boolean secretBased, boolean deletable, boolean enabled,
                      boolean secretConfigured, LocalDateTime createdAt) {
    }

    record CreatedClient(ClientView client, String secret) {
    }
}
