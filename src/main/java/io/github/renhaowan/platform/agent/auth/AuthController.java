package io.github.renhaowan.platform.agent.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户登录与身份交换入口。
 * <ul>
 *   <li>{@code POST /api/v1/auth/login} {username,password} → {token, platformRoles, businessRoles,
 *       platformPermissions, businessPermissions}（管理后台，cid=console）；</li>
 *   <li>{@code POST /api/v1/auth/exchange} {provider, ..., clientId, clientSecret} → 外部身份换平台 JWT
 *       （调用方凭证 + 已验签外部身份；未绑定或停用 → 401）。</li>
 * </ul>
 * <p>除登录、身份交换与 Actuator 外，其余端点都要求 Bearer JWT：{@code /api/v1/chat}、
 * {@code /api/v1/confirm}、{@code /api/v1/tools}、{@code /api/v1/sessions/**} 与
 * {@code /admin/**}（未标 {@link Anonymous} 的接口一律要求 Bearer JWT）。
 */
@RestController
public class AuthController {

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
    }

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @Anonymous
    @PostMapping("/api/v1/auth/login")
    public AuthService.LoginResult login(@RequestBody @Valid LoginRequest request) {
        return authService.login(request.username(), request.password());
    }

    @Anonymous
    @PostMapping("/api/v1/auth/exchange")
    public AuthService.ExchangeResult exchange(@RequestBody @Valid ExchangeRequest request) {
        return authService.exchange(request);
    }
}
