package io.github.renhaowan.platform.gateway.usertoken.impl;

import io.github.renhaowan.platform.gateway.credential.CredentialUnavailableException;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.usertoken.OAuthClientConfig;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenProperties;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 绑定与 OAuth 用例共享的配置读取：OAuth 客户端、回调地址与授权地址拼装。 */
@Slf4j
@Component
public class UserTokenOAuthSupport {

    private final SourceConnectionService connectionService;
    private final UserTokenProperties properties;

    public UserTokenOAuthSupport(SourceConnectionService connectionService, UserTokenProperties properties) {
        this.connectionService = connectionService;
        this.properties = properties;
    }

    OAuthResolution inspectOAuthForBind(String sourceKey) {
        SourceConnection connection = connectionService.findConnection(sourceKey).orElse(null);
        if (!UserTokenSupport.isPerUserToken(connection) || !UserTokenSupport.hasVerifyConfig(connection)) {
            return OAuthResolution.none();
        }
        return inspectOAuthConfig(sourceKey);
    }

    OAuthResolution inspectOAuthConfig(String sourceKey) {
        try {
            Optional<SourceConnectionService.ResolvedCredential> resolved = connectionService
                    .resolveCredential(sourceKey, SourceConnectionService.PURPOSE_OAUTH_CLIENT);
            if (resolved.isEmpty()) {
                return OAuthResolution.none();
            }
            OAuthClientConfig config = OAuthClientConfig.parse(resolved.get());
            if (config == null) {
                log.warn("来源 {} 的 OAuth 客户端配置不完整或无效", sourceKey);
                return OAuthResolution.error("OAuth 客户端配置不完整或无效，请联系管理员");
            }
            return OAuthResolution.of(config);
        } catch (CredentialUnavailableException e) {
            log.warn("来源 {} 的 OAuth 客户端凭据无法解密：{}", sourceKey, e.getClass().getSimpleName());
            return OAuthResolution.error("OAuth 客户端凭据无法解密，请联系管理员");
        }
    }

    String buildAuthorizeUrl(OAuthClientConfig config, String state) {
        String base = config.authorizeUrl();
        StringBuilder url = new StringBuilder(base);
        url.append(base.contains("?") ? '&' : '?')
                .append("response_type=code")
                .append("&client_id=").append(urlEncode(config.clientId()))
                .append("&redirect_uri=").append(urlEncode(oauthRedirectUri()))
                .append("&state=").append(urlEncode(state));
        if (config.scope() != null && !config.scope().isBlank()) {
            url.append("&scope=").append(urlEncode(config.scope()));
        }
        return url.toString();
    }

    String oauthRedirectUri() {
        return publicBaseUrl() + "/api/v1/user-tokens/oauth/callback";
    }

    String publicBaseUrl() {
        String baseUrl = properties.getBindPageBaseUrl() == null ? "" : properties.getBindPageBaseUrl().trim();
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        if (baseUrl.isBlank()) {
            throw new IllegalStateException("未配置 PLATFORM_PUBLIC_BASE_URL，无法生成绑定链接与 OAuth 回调地址");
        }
        return baseUrl;
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    record OAuthResolution(OAuthClientConfig config, String error) {
        static OAuthResolution none() {
            return new OAuthResolution(null, null);
        }

        static OAuthResolution of(OAuthClientConfig config) {
            return new OAuthResolution(config, null);
        }

        static OAuthResolution error(String error) {
            return new OAuthResolution(null, error);
        }
    }
}
