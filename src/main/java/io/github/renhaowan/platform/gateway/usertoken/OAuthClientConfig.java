package io.github.renhaowan.platform.gateway.usertoken;

import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 每用户令牌来源的可选 OAuth2 授权码客户端配置（存在 source_credential，purpose=oauth-client）。
 * authorizeUrl/tokenUrl/clientId/scope 为公开配置，clientSecret 为加密敏感配置。
 */
public record OAuthClientConfig(String authorizeUrl, String tokenUrl, String clientId,
                                String clientSecret, String scope) {

    public static final String STRATEGY_TYPE = "oauth2-code";
    public static final String CONFIG_AUTHORIZE_URL = "authorizeUrl";
    public static final String CONFIG_TOKEN_URL = "tokenUrl";
    public static final String CONFIG_CLIENT_ID = "clientId";
    public static final String CONFIG_SCOPE = "scope";
    public static final String CONFIG_CLIENT_SECRET = "clientSecret";

    /** 从已解密凭证解析；配置不完整或不合法返回 null（调用方 fail-closed）。 */
    public static OAuthClientConfig parse(SourceConnectionService.ResolvedCredential credential) {
        if (credential == null) {
            return null;
        }
        Map<String, String> pub = credential.publicConfig() == null ? Map.of() : credential.publicConfig();
        Map<String, String> sec = credential.secretConfig() == null ? Map.of() : credential.secretConfig();
        String authorizeUrl = trimToNull(pub.get(CONFIG_AUTHORIZE_URL));
        String tokenUrl = trimToNull(pub.get(CONFIG_TOKEN_URL));
        String clientId = trimToNull(pub.get(CONFIG_CLIENT_ID));
        String scope = trimToNull(pub.get(CONFIG_SCOPE));
        String clientSecret = sec.get(CONFIG_CLIENT_SECRET);
        if (authorizeUrl == null || tokenUrl == null || clientId == null
                || clientSecret == null || clientSecret.isBlank()
                || !isHttpUrl(authorizeUrl) || !isHttpUrl(tokenUrl)) {
            return null;
        }
        return new OAuthClientConfig(authorizeUrl, tokenUrl, clientId, clientSecret, scope);
    }

    public Map<String, String> publicConfig() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(CONFIG_AUTHORIZE_URL, authorizeUrl);
        map.put(CONFIG_TOKEN_URL, tokenUrl);
        map.put(CONFIG_CLIENT_ID, clientId);
        if (scope != null && !scope.isBlank()) {
            map.put(CONFIG_SCOPE, scope);
        }
        return map;
    }

    public Map<String, String> secretConfig() {
        return Map.of(CONFIG_CLIENT_SECRET, clientSecret);
    }

    private static boolean isHttpUrl(String url) {
        try {
            String scheme = URI.create(url).getScheme();
            return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
