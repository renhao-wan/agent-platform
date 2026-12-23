package io.github.renhaowan.platform.agent.auth;

import jakarta.validation.constraints.NotBlank;

/**
 * 身份交换请求：调用方凭证 + 外部身份凭证。
 * <p>
 * {@code username/password} 是 platform provider 的凭证；{@code code} 是 feishu provider 的
 * OAuth 授权码。外部用户号（open_id）<b>不是</b>由调用方直接传入的字段——那样任何人都能
 * 冒充任意外部身份（决策 11）。
 */
public record ExchangeRequest(
        @NotBlank(message = "provider 不能为空") String provider,
        String username,
        String password,
        String code,
        @NotBlank(message = "clientId 不能为空") String clientId,
        @NotBlank(message = "clientSecret 不能为空") String clientSecret) {
}
