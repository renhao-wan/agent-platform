package io.github.renhaowan.platform.gateway.usertoken;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.common.JsonPathReader;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.ForwardProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 绑定个人令牌时向来源配置的校验地址发一次 GET：2xx 且能按 JSON 路径读出后台用户名才算有效。
 * 401/403 视为令牌无效；其他失败/网络异常只给通用提示，日志不输出令牌、地址或响应体。
 */
@Slf4j
@Component
public class UserTokenVerifier {

    private static final int MAX_RESPONSE_BYTES = 64 * 1024;

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public UserTokenVerifier(ForwardProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(properties.getReadTimeoutMs()));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /**
     * 校验个人令牌并返回业务系统用户名。校验失败抛 {@link UserTokenVerificationException}。
     */
    public String verify(SourceConnection connection, String token) {
        String sourceKey = connection.getSourceKey();
        String verifyUrl = connection.getUserTokenVerifyUrl();
        String usernamePath = connection.getUserTokenUsernameJsonPath();
        if (verifyUrl == null || verifyUrl.isBlank() || usernamePath == null || usernamePath.isBlank()) {
            throw new UserTokenVerificationException(
                    "系统 " + sourceKey + " 的个人令牌绑定配置不完整，请联系管理员",
                    UserTokenVerificationException.Kind.CONFIG_INCOMPLETE);
        }
        String headerName = connection.getUserTokenHeaderName() == null
                || connection.getUserTokenHeaderName().isBlank()
                ? SourceConnectionService.DEFAULT_USER_TOKEN_HEADER : connection.getUserTokenHeaderName();
        String prefix = connection.getUserTokenPrefix() == null
                ? SourceConnectionService.DEFAULT_USER_TOKEN_PREFIX : connection.getUserTokenPrefix();
        try {
            RawResponse response = restClient.get()
                    .uri(URI.create(verifyUrl))
                    .accept(MediaType.APPLICATION_JSON)
                    .header(headerName, prefix + token)
                    .exchange((request, res) -> new RawResponse(res.getStatusCode().value(),
                            new String(res.getBody().readNBytes(MAX_RESPONSE_BYTES), StandardCharsets.UTF_8)));
            if (response.status() == 401 || response.status() == 403) {
                log.warn("来源 {} 个人令牌校验被拒绝：HTTP {}", sourceKey, response.status());
                throw new UserTokenVerificationException("个人令牌无效或已过期，请检查后重试",
                        UserTokenVerificationException.Kind.TOKEN_INVALID);
            }
            if (response.status() < 200 || response.status() >= 300) {
                log.warn("来源 {} 个人令牌校验返回 HTTP {}", sourceKey, response.status());
                throw new UserTokenVerificationException("无法校验个人令牌，请稍后重试",
                    UserTokenVerificationException.Kind.UPSTREAM);
            }
            JsonNode root = objectMapper.readTree(response.body());
            String username = JsonPathReader.readText(root, usernamePath);
            if (username == null) {
                log.warn("来源 {} 个人令牌校验响应缺少用户名", sourceKey);
                throw new UserTokenVerificationException("个人令牌校验失败，请联系管理员",
                        UserTokenVerificationException.Kind.UPSTREAM);
            }
            return username;
        } catch (UserTokenVerificationException e) {
            throw e;
        } catch (Exception e) {
            log.warn("来源 {} 个人令牌校验请求失败：{}", sourceKey, e.getClass().getSimpleName());
            throw new UserTokenVerificationException("无法校验个人令牌，请稍后重试",
                    UserTokenVerificationException.Kind.UPSTREAM);
        }
    }

    private record RawResponse(int status, String body) {
    }
}
