package io.github.renhaowan.platform.agent.auth;

/**
 * 身份提供方验证凭证所需的材料：由登录入口或交换请求转换为各提供方自己的凭证格式。
 */
public record IdentityCredentials(String username, String password, String code) {

    public static IdentityCredentials from(ExchangeRequest request) {
        if (request == null) {
            return new IdentityCredentials(null, null, null);
        }
        return new IdentityCredentials(request.username(), request.password(), request.code());
    }

    public static IdentityCredentials local(String username, String password) {
        return new IdentityCredentials(username, password, null);
    }
}
