package io.github.renhaowan.platform.agent.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户登录与身份交换入口。
 * <ul>
 *   <li>{@code POST /api/v1/auth/login} {username,password} → {token, role, permissions}（控制台，cid=console）；</li>
 *   <li>{@code POST /api/v1/auth/exchange} {provider, ..., clientId, clientSecret} → 外部身份换平台 JWT
 *       （调用方凭证 + 已验签外部身份；未绑定或停用 → 401）。</li>
 * </ul>
 * <p>登录、交换、静态页与 Actuator 之外，其余端点都要求 Bearer JWT：{@code /api/v1/chat}、
 * {@code /api/v1/confirm}、{@code /api/v1/tools}、{@code /api/v1/sessions/**} 与
 * {@code /admin/**}（见 {@link JwtAuthFilter#requiresAuth}）。
 */
@RestController
public class AuthController {

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
    }

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/api/v1/auth/login")
    public AuthService.LoginResult login(@RequestBody @Valid LoginRequest request) {
        return authService.login(request.username(), request.password());
    }

    @PostMapping("/api/v1/auth/exchange")
    public AuthService.ExchangeResult exchange(@RequestBody @Valid ExchangeRequest request) {
        return authService.exchange(request);
    }
}
