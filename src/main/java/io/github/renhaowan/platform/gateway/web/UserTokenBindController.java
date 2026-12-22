package io.github.renhaowan.platform.gateway.web;

import io.github.renhaowan.platform.agent.auth.Anonymous;
import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenProperties;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenVerificationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 每用户令牌的受保护绑定页接口（决策 16 第三阶段）。
 * <p>
 * 不走平台 JWT：凭飞书下发的一次性随机绑定码访问，码只存摘要、有有效期且使用一次即失效。
 * 查询与提交都只返回来源、后台用户名与状态，不回显令牌或密文；校验失败不消耗绑定码，
 * 绑定成功后才标记已使用。OAuth 授权入口与回调同样公开，但由绑定码 + 一次性 state 保护，
 * 回调失败统一跳回绑定页展示安全提示。
 */
@Slf4j
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/v1/user-tokens")
@Anonymous
public class UserTokenBindController {

    public record BindTokenRequest(@NotBlank(message = "个人令牌不能为空")
                                   @Size(max = 8192, message = "个人令牌过长") String token) {
    }

    private final UserTokenService userTokenService;
    private final UserTokenProperties properties;

    @GetMapping("/bind/{code}")
    public ApiResponse<UserTokenService.BindCodeView> inspect(@PathVariable String code) {
        return ApiResponse.ok(userTokenService.inspectBindCode(code));
    }

    @PostMapping("/bind/{code}")
    public ApiResponse<UserTokenService.BindResult> bind(
            @PathVariable String code, @RequestBody @Valid BindTokenRequest request) {
        return ApiResponse.ok(userTokenService.bind(code, request.token()));
    }

    /** 从绑定页点击「通过业务系统授权绑定」：302 跳到业务系统授权页。 */
    @GetMapping("/oauth/authorize")
    public ResponseEntity<Void> oauthAuthorize(@RequestParam String code) {
        try {
            String redirect = userTokenService.startOAuth(code);
            return ResponseEntity.status(302).location(URI.create(redirect)).build();
        } catch (IllegalArgumentException e) {
            return redirectError(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("发起 OAuth 授权失败：{}", e.getClass().getSimpleName());
            return redirectError("发起授权失败，请在飞书重新发送 /bind 获取新的链接");
        }
    }

    /** 业务系统 OAuth 授权回调：换取并校验令牌，成功或失败都跳回绑定落地页。 */
    @GetMapping("/oauth/callback")
    public ResponseEntity<Void> oauthCallback(@RequestParam(required = false) String state,
                                              @RequestParam(required = false) String code,
                                              @RequestParam(required = false) String error) {
        try {
            UserTokenService.BindResult result = userTokenService.completeOAuth(state, code, error);
            return redirectTo("oauth=success&sourceKey=" + encode(result.sourceKey())
                    + "&username=" + encode(result.backendUsername()));
        } catch (IllegalArgumentException | UserTokenVerificationException e) {
            return redirectError(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("OAuth 授权回调失败：{}", e.getClass().getSimpleName());
            return redirectError("授权绑定失败，请在飞书重新发送 /bind 获取新的链接");
        }
    }

    private ResponseEntity<Void> redirectError(String message) {
        String safe = message == null || message.isBlank()
                ? "授权绑定失败，请在飞书重新发送 /bind 获取新的链接" : message;
        return redirectTo("oauth=error&message=" + encode(safe));
    }

    private ResponseEntity<Void> redirectTo(String query) {
        String base = properties.getBindPageBaseUrl() == null ? "" : properties.getBindPageBaseUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.isBlank()) {
            log.warn("未配置 PLATFORM_PUBLIC_BASE_URL，无法跳转绑定页面");
            return ResponseEntity.status(503).build();
        }
        return ResponseEntity.status(302).location(URI.create(base + "/bind-token?" + query)).build();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
