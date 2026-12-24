package io.github.renhaowan.platform.agent.auth.impl;

import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.AuthService;
import io.github.renhaowan.platform.agent.auth.ExchangeRequest;
import io.github.renhaowan.platform.agent.auth.IdentityCredentials;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import io.github.renhaowan.platform.agent.auth.IdentityProviderRegistry;
import io.github.renhaowan.platform.agent.auth.InvalidCredentialsException;
import io.github.renhaowan.platform.agent.auth.JwtService;
import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserIdentityService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** AuthService 接口实现：本地密码认证（共享组件）+ 身份交换 + JWT 签发。 */
@Slf4j
@RequiredArgsConstructor
@Service
public class AuthServiceImpl implements AuthService {

    private final JwtService jwtService;
    private final RbacService rbacService;
    private final ApiClientService apiClientService;
    private final UserIdentityService userIdentityService;
    private final IdentityProviderRegistry providerRegistry;

    @Override
    public LoginResult login(String username, String password) {
        ResolvedAccount account = authenticate(LocalIdentityProvider.PROVIDER,
                IdentityCredentials.local(username, password), "用户名或密码错误");
        String token = jwtService.issue(account.uid(), ApiClientService.CONSOLE_CLIENT_ID);
        UserPrincipal principal = account.principal();
        return new LoginResult(token, principal.platformRoles(), principal.businessRoles(),
                principal.platformPermissions(), principal.businessPermissions());
    }

    @Override
    public ExchangeResult exchange(ExchangeRequest request) {
        if (request == null || !apiClientService.authenticate(request.clientId(), request.clientSecret())) {
            throw new InvalidCredentialsException("客户端凭证无效");
        }
        String providerName = request.provider() == null ? "" : request.provider().strip();
        ResolvedAccount account = authenticate(providerName, IdentityCredentials.from(request), "外部身份验证失败");
        String token = jwtService.issue(account.uid(), request.clientId());
        UserPrincipal principal = account.principal();
        return new ExchangeResult(token, principal.platformRoles(), principal.businessRoles(),
                principal.platformPermissions(), principal.businessPermissions(),
                request.clientId(), providerName);
    }

    private ResolvedAccount authenticate(String providerName, IdentityCredentials credentials,
                                         String verifyFailedMessage) {
        IdentityProvider provider = providerRegistry.find(providerName)
                .orElseThrow(() -> new InvalidCredentialsException("不支持的身份提供方：" + providerName));
        String externalUserId = provider.verify(credentials)
                .orElseThrow(() -> new InvalidCredentialsException(verifyFailedMessage));
        Long uid = userIdentityService.findUserId(provider.provider(), externalUserId)
                .orElseThrow(() -> new InvalidCredentialsException("账号未绑定平台用户，请联系管理员绑定"));
        UserPrincipal principal = rbacService.loadPrincipal(uid)
                .orElseThrow(() -> new InvalidCredentialsException("账号已停用"));
        return new ResolvedAccount(uid, principal);
    }

    private record ResolvedAccount(long uid, UserPrincipal principal) {
    }
}
