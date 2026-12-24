package io.github.renhaowan.platform.agent.auth;

import java.util.Set;

/**
 * 用户登录与身份交换：校验凭证并签发 JWT 会话令牌。
 */
public interface AuthService {

    /**
     * 控制台登录：校验本地账号密码。
     *
     * @return token 只证明身份（uid + cid=console）；平台/业务角色与权限供前端渲染入口与操作差异
     * @throws InvalidCredentialsException 用户名或密码错误 / 账号已停用
     */
    LoginResult login(String username, String password);

    /**
     * 身份交换：有效 api_client 凭证 + 已验签的外部身份 → 平台 JWT。
     * <p>
     * 信任边界：先验调用方凭证，再由 {@link IdentityProvider} 验明外部身份（绝不裸信传入的
     * open_id），最后要求该外部身份已在 {@code user_identity} 绑定且平台账号启用，任一环节不通过 → 401。
     *
     * @throws InvalidCredentialsException 客户端凭证无效 / 外部身份验证失败 / 未绑定 / 账号停用
     */
    ExchangeResult exchange(ExchangeRequest request);

    record LoginResult(String token, Set<String> platformRoles, Set<String> businessRoles,
                       Set<String> platformPermissions, Set<String> businessPermissions) {
    }

    record ExchangeResult(String token, Set<String> platformRoles, Set<String> businessRoles,
                          Set<String> platformPermissions, Set<String> businessPermissions,
                          String clientId, String provider) {
    }
}
