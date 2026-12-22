package io.github.renhaowan.platform.gateway.forward.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.renhaowan.platform.gateway.forward.ForwardProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 通用表单登录换令牌策略（共享服务账号等平台级账号场景）。
 * <p>
 * 公开配置（{@code publicConfig}）保存登录地址、字段名、令牌 JSON 位置、刷新接口、过期与提前刷新时间、
 * 令牌前缀与账号名；敏感配置（{@code secretConfig}）只保存密码（加密入库、只写不回显）。
 * 令牌只缓存在内存（{@link DynamicTokenCache}），按来源 + 用途单飞；凭证变更或来源禁用/下线时缓存立即失效。
 * 登录、刷新失败一律 fail-closed，不发送未鉴权请求；异常细节只进脱敏日志，日志不输出密码与令牌。
 */
@Slf4j
@Component
public class FormLoginTokenAuthStrategy implements AuthStrategy {

    public static final String TYPE = "form-login-token";

    public static final String CONFIG_LOGIN_URL = "loginUrl";
    public static final String CONFIG_CONTENT_TYPE = "contentType";
    public static final String CONFIG_USERNAME_FIELD = "usernameField";
    public static final String CONFIG_PASSWORD_FIELD = "passwordField";
    public static final String CONFIG_USERNAME = "username";
    public static final String CONFIG_TOKEN_JSON_PATH = "tokenJsonPath";
    public static final String CONFIG_REFRESH_URL = "refreshUrl";
    public static final String CONFIG_REFRESH_TOKEN_FIELD = "refreshTokenField";
    public static final String CONFIG_REFRESH_TOKEN_JSON_PATH = "refreshTokenJsonPath";
    public static final String CONFIG_TOKEN_TTL_SECONDS = "tokenTtlSeconds";
    public static final String CONFIG_REFRESH_AHEAD_SECONDS = "refreshAheadSeconds";
    public static final String CONFIG_TOKEN_PREFIX = "tokenPrefix";

    public static final String CONFIG_PASSWORD = "password";

    public static final String CONTENT_TYPE_JSON = "application/json";
    public static final String CONTENT_TYPE_FORM = "application/x-www-form-urlencoded";
    public static final String DEFAULT_USERNAME_FIELD = "username";
    public static final String DEFAULT_PASSWORD_FIELD = "password";
    public static final String DEFAULT_REFRESH_TOKEN_FIELD = "refreshToken";
    public static final String DEFAULT_TOKEN_PREFIX = "Bearer ";
    public static final long DEFAULT_TOKEN_TTL_SECONDS = 3600L;
    public static final long DEFAULT_REFRESH_AHEAD_SECONDS = 60L;
    public static final long MAX_TOKEN_TTL_SECONDS = 31_536_000L;

    public static final String AUTHORIZATION_HEADER = "Authorization";

    private static final int MAX_RESPONSE_BYTES = 64 * 1024;

    private final RestClient restClient;
    private final DynamicTokenCache tokenCache;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public FormLoginTokenAuthStrategy(ForwardProperties properties, DynamicTokenCache tokenCache) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(properties.getReadTimeoutMs()));
        this.restClient = RestClient.builder().requestFactory(factory).build();
        this.tokenCache = tokenCache;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public Map<String, String> normalizePublicConfig(Map<String, String> input, String label) {
        return normalizePublic(input, label);
    }

    @Override
    public Map<String, String> normalizeSecretConfig(Map<String, String> input, String label) {
        String password = input == null ? null : input.get(CONFIG_PASSWORD);
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException(label + "的 password 不能为空");
        }
        return Map.of(CONFIG_PASSWORD, password);
    }

    @Override
    public boolean supportsRefresh() {
        return true;
    }

    @Override
    public AuthResult apply(AuthContext context) {
        Config config = Config.parse(context.publicConfig(), context.secretConfig());
        if (config == null) {
            return AuthResult.failure("表单登录凭证配置不完整");
        }
        String sourceKey = safeSourceKey(context);
        DynamicTokenCache.TokenResult result = tokenCache.getOrFetch(
                sourceKey, context.purpose(), config.ttlSeconds(), config.refreshAheadSeconds(), existing -> {
                    boolean canRefresh = existing != null && config.refreshUrl() != null
                            && existing.refreshToken() != null && !existing.refreshToken().isBlank();
                    return fetchToken(context, sourceKey, config, canRefresh, canRefresh ? existing : null);
                });
        return toAuthResult(result, config);
    }

    @Override
    public AuthResult refresh(AuthContext context, AuthResult previousAuth) {
        Config config = Config.parse(context.publicConfig(), context.secretConfig());
        if (config == null) {
            return AuthResult.failure("表单登录凭证配置不完整");
        }
        String sourceKey = safeSourceKey(context);
        String previousToken = extractPreviousToken(previousAuth, config.tokenPrefix());
        DynamicTokenCache.TokenResult result = tokenCache.refresh(
                sourceKey, context.purpose(), config.ttlSeconds(), config.refreshAheadSeconds(), previousToken,
                existing -> fetchToken(context, sourceKey, config, true, existing));
        return toAuthResult(result, config);
    }

    private DynamicTokenCache.TokenResult fetchToken(AuthContext context, String sourceKey, Config config,
                                                     boolean refresh, DynamicTokenCache.CachedToken existing) {
        if (refresh && config.refreshUrl() != null) {
            String refreshToken = existing == null ? null : existing.refreshToken();
            if (refreshToken == null || refreshToken.isBlank()) {
                log.warn("来源 {} 需要刷新令牌但缓存中没有可用的刷新令牌", sourceKey);
                return DynamicTokenCache.TokenResult.failure("缺少刷新令牌");
            }
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put(config.refreshTokenField(), refreshToken);
            return callTokenEndpoint(sourceKey, config, config.refreshUrl(), fields, true, refreshToken);
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put(config.usernameField(), config.username());
        fields.put(config.passwordField(), config.password());
        return callTokenEndpoint(sourceKey, config, config.loginUrl(), fields, false, null);
    }

    private DynamicTokenCache.TokenResult callTokenEndpoint(String sourceKey, Config config, String url,
                                                            Map<String, String> fields, boolean refresh,
                                                            String existingRefreshToken) {
        String stage = refresh ? "刷新" : "登录";
        try {
            String payload = buildPayload(fields, config.contentType());
            MediaType mediaType = new MediaType(
                    MediaType.parseMediaType(config.contentType()), StandardCharsets.UTF_8);
            RawResponse response = restClient.post()
                    .uri(URI.create(url))
                    .contentType(mediaType)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(payload.getBytes(StandardCharsets.UTF_8))
                    .exchange((request, res) -> new RawResponse(res.getStatusCode().value(),
                            new String(res.getBody().readNBytes(MAX_RESPONSE_BYTES), StandardCharsets.UTF_8)));
            if (response.status() < 200 || response.status() >= 300) {
                log.warn("来源 {} 表单{}返回 HTTP {}", sourceKey, stage, response.status());
                return DynamicTokenCache.TokenResult.failure(stage + "失败（HTTP " + response.status() + "）");
            }
            JsonNode root = objectMapper.readTree(response.body());
            String token = readText(root, config.tokenJsonPath());
            if (token == null) {
                log.warn("来源 {} 表单{}响应缺少令牌", sourceKey, stage);
                return DynamicTokenCache.TokenResult.failure(stage + "响应缺少令牌");
            }
            String refreshToken = existingRefreshToken;
            if (config.refreshTokenJsonPath() != null) {
                String parsed = readText(root, config.refreshTokenJsonPath());
                if (parsed != null) {
                    refreshToken = parsed;
                }
            }
            return DynamicTokenCache.TokenResult.ok(token, refreshToken);
        } catch (Exception e) {
            // 只记来源与异常类名，不输出响应体、地址或凭据
            log.warn("来源 {} 表单{}请求失败：{}", sourceKey, stage, e.getClass().getSimpleName());
            return DynamicTokenCache.TokenResult.failure(stage + "请求失败");
        }
    }

    private String buildPayload(Map<String, String> fields, String contentType) throws Exception {
        if (CONTENT_TYPE_FORM.equals(contentType)) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                if (sb.length() > 0) {
                    sb.append('&');
                }
                sb.append(java.net.URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                        .append('=')
                        .append(java.net.URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(),
                                StandardCharsets.UTF_8));
            }
            return sb.toString();
        }
        ObjectNode node = objectMapper.createObjectNode();
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            node.put(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
        }
        return objectMapper.writeValueAsString(node);
    }

    private AuthResult toAuthResult(DynamicTokenCache.TokenResult result, Config config) {
        if (result == null || !result.success()) {
            return AuthResult.failure(result == null ? "令牌获取失败" : result.error());
        }
        String prefix = config.tokenPrefix() == null ? "" : config.tokenPrefix();
        return AuthResult.ok(Map.of(AUTHORIZATION_HEADER, prefix + result.accessToken()));
    }

    private static String extractPreviousToken(AuthResult previousAuth, String tokenPrefix) {
        if (previousAuth == null) {
            return null;
        }
        String header = previousAuth.headers().get(AUTHORIZATION_HEADER);
        if (header == null) {
            return null;
        }
        String prefix = tokenPrefix == null ? "" : tokenPrefix;
        if (prefix.isEmpty()) {
            return header;
        }
        return header.startsWith(prefix) ? header.substring(prefix.length()) : null;
    }

    /** 统一请求格式：缺省 JSON；仅接受 JSON 与 application/x-www-form-urlencoded。 */
    public static String normalizeContentType(String raw) {
        if (raw == null) {
            return CONTENT_TYPE_JSON;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return CONTENT_TYPE_JSON;
        }
        String normalized = trimmed.toLowerCase(Locale.ROOT);
        if (CONTENT_TYPE_JSON.equals(normalized) || CONTENT_TYPE_FORM.equals(normalized)) {
            return normalized;
        }
        return null;
    }

    /** 校验并补齐表单登录公开配置的默认值；供管理员保存与运行时解析共用同一份规则。 */
    private static Map<String, String> normalizePublic(Map<String, String> input, String label) {
        Map<String, String> values = input == null ? Map.of() : input;
        String loginUrl = trimToNull(values.get(CONFIG_LOGIN_URL));
        if (loginUrl == null) {
            throw new IllegalArgumentException(label + "的 loginUrl 不能为空");
        }
        validateHttpUrl(loginUrl, label + "的 loginUrl");
        String contentType = normalizeContentType(values.get(CONFIG_CONTENT_TYPE));
        if (contentType == null) {
            throw new IllegalArgumentException(label
                    + "的 contentType 只支持 application/json 或 application/x-www-form-urlencoded");
        }
        String usernameField = defaultIfBlank(values.get(CONFIG_USERNAME_FIELD), DEFAULT_USERNAME_FIELD);
        String passwordField = defaultIfBlank(values.get(CONFIG_PASSWORD_FIELD), DEFAULT_PASSWORD_FIELD);
        String username = trimToNull(values.get(CONFIG_USERNAME));
        if (username == null) {
            throw new IllegalArgumentException(label + "的 username 不能为空");
        }
        String tokenJsonPath = trimToNull(values.get(CONFIG_TOKEN_JSON_PATH));
        if (tokenJsonPath == null) {
            throw new IllegalArgumentException(label + "的 tokenJsonPath 不能为空");
        }
        long ttlSeconds = parseLongInput(values.get(CONFIG_TOKEN_TTL_SECONDS), DEFAULT_TOKEN_TTL_SECONDS);
        if (ttlSeconds <= 0 || ttlSeconds > MAX_TOKEN_TTL_SECONDS) {
            throw new IllegalArgumentException(label + "的 tokenTtlSeconds 超出范围（1–"
                    + MAX_TOKEN_TTL_SECONDS + "）");
        }
        long refreshAhead = parseLongInput(values.get(CONFIG_REFRESH_AHEAD_SECONDS), DEFAULT_REFRESH_AHEAD_SECONDS);
        if (refreshAhead < 0 || refreshAhead >= ttlSeconds) {
            throw new IllegalArgumentException(label
                    + "的 refreshAheadSeconds 必须不小于 0 且小于 tokenTtlSeconds");
        }
        String tokenPrefix = values.containsKey(CONFIG_TOKEN_PREFIX) && values.get(CONFIG_TOKEN_PREFIX) != null
                ? values.get(CONFIG_TOKEN_PREFIX) : DEFAULT_TOKEN_PREFIX;
        String refreshUrl = trimToNull(values.get(CONFIG_REFRESH_URL));
        String refreshTokenField = defaultIfBlank(
                values.get(CONFIG_REFRESH_TOKEN_FIELD), DEFAULT_REFRESH_TOKEN_FIELD);
        String refreshTokenJsonPath = trimToNull(values.get(CONFIG_REFRESH_TOKEN_JSON_PATH));
        if (refreshUrl != null) {
            validateHttpUrl(refreshUrl, label + "的 refreshUrl");
            if (refreshTokenJsonPath == null) {
                throw new IllegalArgumentException(label + "配置 refreshUrl 时必须提供 refreshTokenJsonPath");
            }
        }

        Map<String, String> normalized = new LinkedHashMap<>();
        normalized.put(CONFIG_LOGIN_URL, loginUrl);
        normalized.put(CONFIG_CONTENT_TYPE, contentType);
        normalized.put(CONFIG_USERNAME_FIELD, usernameField);
        normalized.put(CONFIG_PASSWORD_FIELD, passwordField);
        normalized.put(CONFIG_USERNAME, username);
        normalized.put(CONFIG_TOKEN_JSON_PATH, tokenJsonPath);
        normalized.put(CONFIG_TOKEN_TTL_SECONDS, Long.toString(ttlSeconds));
        normalized.put(CONFIG_REFRESH_AHEAD_SECONDS, Long.toString(refreshAhead));
        normalized.put(CONFIG_TOKEN_PREFIX, tokenPrefix);
        if (refreshUrl != null) {
            normalized.put(CONFIG_REFRESH_URL, refreshUrl);
            normalized.put(CONFIG_REFRESH_TOKEN_FIELD, refreshTokenField);
            normalized.put(CONFIG_REFRESH_TOKEN_JSON_PATH, refreshTokenJsonPath);
        }
        return normalized;
    }

    private static long parseLongInput(String raw, long fallback) {
        String value = trimToNull(raw);
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("数值配置必须是整数：" + value);
        }
    }

    private static String defaultIfBlank(String value, String fallback) {
        String trimmed = trimToNull(value);
        return trimmed == null ? fallback : trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static void validateHttpUrl(String url, String label) {
        java.net.URI uri;
        try {
            uri = java.net.URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(label + "不合法：" + url);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException(label + "必须是 http(s) URL：" + url);
        }
    }

    private static String safeSourceKey(AuthContext context) {
        return context.sourceKey() == null ? "" : context.sourceKey();
    }

    /** 按点路径读取 JSON 字符串或数字，支持 {@code $.data.accessToken}、{@code data.tokens[0].value}。 */
    static String readText(JsonNode root, String path) {
        return io.github.renhaowan.platform.common.JsonPathReader.readText(root, path);
    }

    private record RawResponse(int status, String body) {
    }

    private record Config(String loginUrl, String contentType, String usernameField, String passwordField,
                          String username, String password, String tokenJsonPath, String refreshUrl,
                          String refreshTokenField, String refreshTokenJsonPath, long ttlSeconds,
                          long refreshAheadSeconds, String tokenPrefix) {

        static Config parse(Map<String, String> publicConfig, Map<String, String> secretConfig) {
            if (publicConfig == null || secretConfig == null) {
                return null;
            }
            String password = secretConfig.get(CONFIG_PASSWORD);
            if (password == null || password.isBlank()) {
                return null;
            }
            Map<String, String> normalized;
            try {
                normalized = normalizePublic(publicConfig, "表单登录凭证");
            } catch (IllegalArgumentException e) {
                return null;
            }
            return new Config(normalized.get(CONFIG_LOGIN_URL), normalized.get(CONFIG_CONTENT_TYPE),
                    normalized.get(CONFIG_USERNAME_FIELD), normalized.get(CONFIG_PASSWORD_FIELD),
                    normalized.get(CONFIG_USERNAME), password, normalized.get(CONFIG_TOKEN_JSON_PATH),
                    normalized.get(CONFIG_REFRESH_URL), normalized.get(CONFIG_REFRESH_TOKEN_FIELD),
                    normalized.get(CONFIG_REFRESH_TOKEN_JSON_PATH),
                    Long.parseLong(normalized.get(CONFIG_TOKEN_TTL_SECONDS)),
                    Long.parseLong(normalized.get(CONFIG_REFRESH_AHEAD_SECONDS)),
                    normalized.get(CONFIG_TOKEN_PREFIX));
        }
    }
}
