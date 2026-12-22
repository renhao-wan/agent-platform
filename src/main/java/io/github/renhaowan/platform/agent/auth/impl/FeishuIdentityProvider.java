package io.github.renhaowan.platform.agent.auth.impl;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.renhaowan.platform.agent.auth.IdentityCredentials;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 飞书身份提供方：用 OAuth 授权 code 向飞书换取 open_id（应用级标识）。
 * <p>
 * 信任模型：open_id 不由调用方直接传入，而是平台用 app_id/app_secret 换得应用凭证后向飞书
 * 验明 code 得到的，因此不可伪造。未配置 app_id/app_secret 时一律验签失败（不放行）。
 * 流程：app_access_token（缓存到过期前）→ oidc/access_token 换 user_access_token →
 * user_info 取 open_id（access_token 接口只返回 token 字段，不含用户信息）。
 * 长连接事件（阶段 4）由 SDK 验签后直接拿到 open_id，不必经过本交换路径。
 */
@Slf4j
@Component
public class FeishuIdentityProvider implements IdentityProvider {

    public static final String PROVIDER = "feishu";

    private static final long DEFAULT_APP_TOKEN_TTL_SECONDS = 7200;
    /** 提前 60 秒视为过期，避免边界上拿着即将失效的凭证去换码。 */
    private static final long APP_TOKEN_EXPIRY_MARGIN_SECONDS = 60;

    private record CachedAppToken(String token, long expiresAtMs) {
    }

    private final RestClient restClient;
    private final String baseUrl;
    private final String appId;
    private final String appSecret;
    private volatile CachedAppToken cachedAppToken;

    public FeishuIdentityProvider(
            @Value("${platform.auth.feishu.base-url:https://open.feishu.cn}") String baseUrl,
            @Value("${platform.auth.feishu.app-id:}") String appId,
            @Value("${platform.auth.feishu.app-secret:}") String appSecret,
            @Value("${platform.auth.feishu.connect-timeout-ms:3000}") long connectTimeoutMs,
            @Value("${platform.auth.feishu.read-timeout-ms:5000}") long readTimeoutMs) {
        this.baseUrl = baseUrl == null ? "https://open.feishu.cn" : baseUrl.replaceAll("/+$", "");
        this.appId = appId == null ? "" : appId;
        this.appSecret = appSecret == null ? "" : appSecret;
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public String displayName() {
        return "飞书";
    }

    @Override
    public String externalIdHint() {
        return "飞书用户填应用内用户编号（open_id，ou_ 开头）";
    }

    @Override
    public Optional<String> verify(IdentityCredentials credentials) {
        if (credentials == null || credentials.code() == null || credentials.code().isBlank()) {
            return Optional.empty();
        }
        if (appId.isBlank() || appSecret.isBlank()) {
            log.warn("飞书身份交换不可用：未配置 app-id / app-secret");
            return Optional.empty();
        }
        try {
            String appAccessToken = fetchAppAccessToken();
            if (appAccessToken == null) {
                return Optional.empty();
            }
            JsonNode tokenResponse = restClient.post()
                    .uri(baseUrl + "/open-apis/authen/v1/oidc/access_token")
                    .header("Authorization", "Bearer " + appAccessToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("grant_type", "authorization_code", "code", credentials.code().strip()))
                    .retrieve()
                    .body(JsonNode.class);
            if (tokenResponse == null || tokenResponse.path("code").asInt(-1) != 0) {
                log.warn("飞书授权码换取 user_access_token 失败：code={}",
                        tokenResponse == null ? "null" : tokenResponse.path("code").asText());
                return Optional.empty();
            }
            String userAccessToken = tokenResponse.path("data").path("access_token").asText("");
            if (userAccessToken.isBlank()) {
                log.warn("飞书授权码响应缺少 access_token");
                return Optional.empty();
            }
            JsonNode userInfo = restClient.get()
                    .uri(baseUrl + "/open-apis/authen/v1/user_info")
                    .header("Authorization", "Bearer " + userAccessToken)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .retrieve()
                    .body(JsonNode.class);
            if (userInfo == null || userInfo.path("code").asInt(-1) != 0) {
                log.warn("飞书获取用户信息失败：code={}",
                        userInfo == null ? "null" : userInfo.path("code").asText());
                return Optional.empty();
            }
            String openId = userInfo.path("data").path("open_id").asText("");
            return openId.isBlank() ? Optional.empty() : Optional.of(openId);
        } catch (Exception e) {
            log.warn("飞书身份交换调用失败：{}", e.getMessage());
            return Optional.empty();
        }
    }

    private synchronized String fetchAppAccessToken() throws Exception {
        long now = System.currentTimeMillis();
        CachedAppToken cached = cachedAppToken;
        if (cached != null && now < cached.expiresAtMs()) {
            return cached.token();
        }
        JsonNode token = restClient.post()
                .uri(baseUrl + "/open-apis/auth/v3/app_access_token/internal")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("app_id", appId, "app_secret", appSecret))
                .retrieve()
                .body(JsonNode.class);
        if (token == null || token.path("code").asInt(-1) != 0) {
            log.warn("获取飞书 app_access_token 失败：code={}",
                    token == null ? "null" : token.path("code").asText());
            return null;
        }
        String appToken = token.path("app_access_token").asText("");
        if (appToken.isBlank()) {
            appToken = token.path("tenant_access_token").asText("");
        }
        if (appToken.isBlank()) {
            return null;
        }
        long ttlSeconds = token.path("expire").asLong(DEFAULT_APP_TOKEN_TTL_SECONDS);
        long cacheSeconds = Math.max(0, ttlSeconds - APP_TOKEN_EXPIRY_MARGIN_SECONDS);
        cachedAppToken = new CachedAppToken(appToken, now + cacheSeconds * 1000L);
        return appToken;
    }
}
