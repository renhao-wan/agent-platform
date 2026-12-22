package io.github.renhaowan.platform.gateway.usertoken;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.common.JsonPathReader;
import io.github.renhaowan.platform.gateway.forward.ForwardProperties;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * OAuth2 授权码 flow 的令牌端点调用：用授权码 + 客户端凭证 POST application/x-www-form-urlencoded
 * 换取 access_token（及可选 refresh_token）。失败只给通用提示，日志不输出授权码、客户端密钥与令牌。
 */
@Slf4j
@Component
public class OAuthTokenClient {

    private static final int MAX_RESPONSE_BYTES = 64 * 1024;

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OAuthTokenClient(ForwardProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(properties.getReadTimeoutMs()));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public TokenResponse exchange(OAuthClientConfig config, String code, String redirectUri, String sourceKey) {
        String form = "grant_type=authorization_code"
                + "&code=" + encode(code)
                + "&redirect_uri=" + encode(redirectUri)
                + "&client_id=" + encode(config.clientId())
                + "&client_secret=" + encode(config.clientSecret());
        try {
            RawResponse response = restClient.post()
                    .uri(URI.create(config.tokenUrl()))
                    .contentType(new MediaType(MediaType.APPLICATION_FORM_URLENCODED, StandardCharsets.UTF_8))
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form.getBytes(StandardCharsets.UTF_8))
                    .exchange((request, res) -> new RawResponse(res.getStatusCode().value(),
                            new String(res.getBody().readNBytes(MAX_RESPONSE_BYTES), StandardCharsets.UTF_8)));
            if (response.status() < 200 || response.status() >= 300) {
                log.warn("来源 {} OAuth 换取令牌返回 HTTP {}", sourceKey, response.status());
                throw new UserTokenVerificationException("授权换取令牌失败，请稍后重试",
                        UserTokenVerificationException.Kind.UPSTREAM);
            }
            JsonNode root = objectMapper.readTree(response.body());
            String accessToken = JsonPathReader.readText(root, "access_token");
            if (accessToken == null) {
                log.warn("来源 {} OAuth 令牌响应缺少 access_token", sourceKey);
                throw new UserTokenVerificationException("授权响应缺少令牌，请联系管理员",
                        UserTokenVerificationException.Kind.UPSTREAM);
            }
            String refreshToken = JsonPathReader.readText(root, "refresh_token");
            return new TokenResponse(accessToken, refreshToken);
        } catch (UserTokenVerificationException e) {
            throw e;
        } catch (Exception e) {
            log.warn("来源 {} OAuth 换取令牌请求失败：{}", sourceKey, e.getClass().getSimpleName());
            throw new UserTokenVerificationException("无法连接授权服务，请稍后重试",
                    UserTokenVerificationException.Kind.UPSTREAM);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    public record TokenResponse(String accessToken, String refreshToken) {
    }

    private record RawResponse(int status, String body) {
    }
}
