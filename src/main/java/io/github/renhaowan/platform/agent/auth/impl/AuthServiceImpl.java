package io.github.renhaowan.platform.agent.auth.impl;

import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.AuthService;
import io.github.renhaowan.platform.agent.auth.ExchangeRequest;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import io.github.renhaowan.platform.agent.auth.InvalidCredentialsException;
import io.github.renhaowan.platform.agent.auth.JwtService;
import io.github.renhaowan.platform.agent.auth.RbacService;
import io.github.renhaowan.platform.agent.auth.UserIdentityService;
import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import java.util.List;
import java.util.Set;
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
    private final List<IdentityProvider> identityProviders;
    private final PasswordAuthenticator passwordAuthenticator;

    @Override
    public LoginResult login(String username, String password) {
        PasswordAuthenticator.Result auth = passwordAuthenticator.authenticate(username, password);
        if (auth.outcome() == PasswordAuthenticator.Outcome.INVALID_CREDENTIALS) {
            throw new InvalidCredentialsException("用户名或密码错误");
        }
        if (auth.outcome() == PasswordAuthenticator.Outcome.DISABLED) {
            throw new InvalidCredentialsException("账号已停用");
        }
        AppUser user = auth.user();
        Set<String> roles = rbacService.rolesOfUser(user.getId());
        Set<String> permissions = rbacService.permissionsOfRoles(roles);
        return new LoginResult(jwtService.issue(user.getId(), ApiClientService.CONSOLE_CLIENT_ID),
                roles, permissions);
    }

    @Override
    public ExchangeResult exchange(ExchangeRequest request) {
        if (request == null || !apiClientService.authenticate(request.clientId(), request.clientSecret())) {
            throw new InvalidCredentialsException("客户端凭证无效");
        }
        String providerName = request.provider() == null ? "" : request.provider().strip();
        IdentityProvider provider = identityProviders.stream()
                .filter(candidate -> candidate.provider().equals(providerName))
                .findFirst()
                .orElseThrow(() -> new InvalidCredentialsException("不支持的身份提供方：" + providerName));
        String externalUserId = provider.verify(request)
                .orElseThrow(() -> new InvalidCredentialsException("外部身份验证失败"));
        Long uid = userIdentityService.findUserId(provider.provider(), externalUserId)
                .orElseThrow(() -> new InvalidCredentialsException("外部账号未绑定平台用户，请联系管理员绑定"));
        UserPrincipal principal = rbacService.loadPrincipal(uid)
                .orElseThrow(() -> new InvalidCredentialsException("账号已停用"));
        String token = jwtService.issue(uid, request.clientId());
        return new ExchangeResult(token, principal.roles(), principal.permissions(),
                request.clientId(), provider.provider());
    }
}
