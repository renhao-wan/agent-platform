package io.github.renhaowan.platform.gateway.usertoken.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.QueryKeywords;
import io.github.renhaowan.platform.common.credential.CredentialAad;
import io.github.renhaowan.platform.common.credential.CredentialEncryption;
import io.github.renhaowan.platform.gateway.credential.CredentialUnavailableException;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenProperties;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenVerificationException;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenVerifier;
import io.github.renhaowan.platform.gateway.usertoken.OAuthClientConfig;
import io.github.renhaowan.platform.gateway.usertoken.OAuthTokenClient;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserToken;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenBindCode;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenOAuthState;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenBindCodeMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenOAuthStateMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** UserTokenService 实现：一次性绑定码只存摘要；个人令牌加密保存、只入不出。 */
@Slf4j
@Service
public class UserTokenServiceImpl implements UserTokenService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_TOKEN_LENGTH = 8192;
    private static final int MAX_REASON_LENGTH = 200;

    private final SourceConnectionService connectionService;
    private final UserTokenMapper tokenMapper;
    private final UserTokenBindCodeMapper bindCodeMapper;
    private final UserTokenOAuthStateMapper oauthStateMapper;
    private final AppUserMapper appUserMapper;
    private final ToolSourceMapper toolSourceMapper;
    private final CredentialEncryption encryption;
    private final UserTokenVerifier verifier;
    private final OAuthTokenClient oauthTokenClient;
    private final UserTokenProperties properties;
    private final Clock clock;

    @Autowired
    public UserTokenServiceImpl(SourceConnectionService connectionService,
                                UserTokenMapper tokenMapper,
                                UserTokenBindCodeMapper bindCodeMapper,
                                UserTokenOAuthStateMapper oauthStateMapper,
                                AppUserMapper appUserMapper,
                                ToolSourceMapper toolSourceMapper,
                                CredentialEncryption encryption,
                                UserTokenVerifier verifier,
                                OAuthTokenClient oauthTokenClient,
                                UserTokenProperties properties) {
        this(connectionService, tokenMapper, bindCodeMapper, oauthStateMapper, appUserMapper, toolSourceMapper,
                encryption, verifier, oauthTokenClient, properties, Clock.systemDefaultZone());
    }

    UserTokenServiceImpl(SourceConnectionService connectionService,
                         UserTokenMapper tokenMapper,
                         UserTokenBindCodeMapper bindCodeMapper,
                         UserTokenOAuthStateMapper oauthStateMapper,
                         AppUserMapper appUserMapper,
                         ToolSourceMapper toolSourceMapper,
                         CredentialEncryption encryption,
                         UserTokenVerifier verifier,
                         OAuthTokenClient oauthTokenClient,
                         UserTokenProperties properties,
                         Clock clock) {
        this.connectionService = connectionService;
        this.tokenMapper = tokenMapper;
        this.bindCodeMapper = bindCodeMapper;
        this.oauthStateMapper = oauthStateMapper;
        this.appUserMapper = appUserMapper;
        this.toolSourceMapper = toolSourceMapper;
        this.encryption = encryption;
        this.verifier = verifier;
        this.oauthTokenClient = oauthTokenClient;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public String issueBindLink(String sourceKey, Long userId) {
        if (userId == null) {
            throw new IllegalArgumentException("缺少平台用户");
        }
        String key = sourceKey == null || sourceKey.isBlank() ? pickBindableSource() : sourceKey.trim();
        SourceConnection connection = connectionService.findConnection(key)
                .orElseThrow(() -> new IllegalArgumentException("系统 " + key + " 未配置连接信息"));
        if (!SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(connection.getIdentityMode())) {
            throw new IllegalArgumentException("系统 " + key + " 未启用个人令牌模式，请联系管理员");
        }
        if (connection.getUserTokenVerifyUrl() == null || connection.getUserTokenVerifyUrl().isBlank()
                || connection.getUserTokenUsernameJsonPath() == null
                || connection.getUserTokenUsernameJsonPath().isBlank()) {
            throw new IllegalArgumentException("系统 " + key + " 的个人令牌绑定配置不完整，请联系管理员");
        }
        ToolSource source = toolSourceMapper.selectById(key);
        if (source == null || source.getEnabled() == null || source.getEnabled() != 1
                || ToolSource.STATUS_RETIRED.equals(source.getStatus())) {
            throw new IllegalArgumentException("系统 " + key + " 未启用或已下线");
        }
        if (appUserMapper.selectById(userId) == null) {
            throw new IllegalArgumentException("平台用户不存在");
        }

        // 同一用户同一来源只保留一个有效绑定码：重新发送后旧链接立即作废
        bindCodeMapper.delete(new QueryWrapper<UserTokenBindCode>()
                .eq("source_key", key).eq("user_id", userId).isNull("used_at"));

        String code = randomCode();
        LocalDateTime now = now();
        UserTokenBindCode row = new UserTokenBindCode();
        row.setCodeHash(sha256(code));
        row.setSourceKey(key);
        row.setUserId(userId);
        row.setCreatedAt(now);
        row.setExpiresAt(now.plusSeconds(properties.getBindCodeTtlSeconds()));
        bindCodeMapper.insert(row);

        String baseUrl = publicBaseUrl();
        return baseUrl + "/bind-token?code=" + code;
    }

    private String pickBindableSource() {
        List<String> sources = listBindableSources();
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("当前没有启用个人令牌模式的业务系统");
        }
        if (sources.size() > 1) {
            throw new IllegalArgumentException("请指定要绑定的系统标识，可选：" + String.join("、", sources));
        }
        return sources.get(0);
    }

    @Override
    public BindCodeView inspectBindCode(String code) {
        UserTokenBindCode row = requireUsableCode(code);
        AppUser user = appUserMapper.selectById(row.getUserId());
        UserToken existing = findToken(row.getSourceKey(), row.getUserId());
        OAuthResolution oauth = inspectOAuthForBind(row.getSourceKey());
        return new BindCodeView(row.getSourceKey(),
                user == null ? null : user.getUsername(),
                existing == null ? null : existing.getBackendUsername(),
                existing == null ? null : existing.getStatus(),
                row.getExpiresAt(),
                oauth.config() != null, oauth.error());
    }

    @Override
    public BindResult bind(String code, String token) {
        String trimmedToken = token == null ? "" : token.strip();
        if (trimmedToken.isEmpty()) {
            throw new IllegalArgumentException("个人令牌不能为空");
        }
        if (trimmedToken.length() > MAX_TOKEN_LENGTH) {
            throw new IllegalArgumentException("个人令牌过长");
        }
        UserTokenBindCode row = requireUsableCode(code);
        SourceConnection connection = connectionService.findConnection(row.getSourceKey())
                .orElseThrow(() -> new IllegalArgumentException("来源不存在或已下线"));
        if (!SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(connection.getIdentityMode())) {
            throw new IllegalArgumentException("该系统未启用个人令牌模式，请联系管理员");
        }
        String backendUsername = verifier.verify(connection, trimmedToken);

        LocalDateTime now = now();
        int consumed = bindCodeMapper.update(null, new UpdateWrapper<UserTokenBindCode>()
                .eq("id", row.getId())
                .isNull("used_at")
                .gt("expires_at", now)
                .set("used_at", now));
        if (consumed == 0) {
            throw new IllegalArgumentException("绑定链接已使用或已过期，请在飞书重新发送 /bind 获取新的链接");
        }

        saveBoundToken(row.getSourceKey(), row.getUserId(), trimmedToken, null, backendUsername, now);
        log.info("用户 {} 已绑定来源 {} 的个人令牌（后台用户名 {}）",
                row.getUserId(), row.getSourceKey(), backendUsername);
        return new BindResult(row.getSourceKey(), backendUsername, STATUS_ACTIVE, now);
    }

    @Override
    public String startOAuth(String bindCode) {
        UserTokenBindCode bindRow = requireUsableCode(bindCode);
        SourceConnection connection = connectionService.findConnection(bindRow.getSourceKey())
                .orElseThrow(() -> new IllegalArgumentException("来源不存在或已下线"));
        if (!SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(connection.getIdentityMode())) {
            throw new IllegalArgumentException("该系统未启用个人令牌模式，请联系管理员");
        }
        OAuthResolution oauth = inspectOAuthConfig(bindRow.getSourceKey());
        if (oauth.config() == null) {
            throw new IllegalArgumentException(oauth.error() != null ? oauth.error()
                    : "该系统未配置 OAuth 授权登录，请直接粘贴个人令牌");
        }
        String state = randomCode();
        LocalDateTime now = now();
        LocalDateTime expiresAt = bindRow.getExpiresAt() == null
                || !bindRow.getExpiresAt().isAfter(now) ? now.plusSeconds(properties.getBindCodeTtlSeconds())
                : bindRow.getExpiresAt();
        oauthStateMapper.delete(new QueryWrapper<UserTokenOAuthState>()
                .eq("source_key", bindRow.getSourceKey())
                .eq("user_id", bindRow.getUserId())
                .isNull("used_at"));
        UserTokenOAuthState stateRow = new UserTokenOAuthState();
        stateRow.setStateHash(sha256(state));
        stateRow.setBindCodeId(bindRow.getId());
        stateRow.setSourceKey(bindRow.getSourceKey());
        stateRow.setUserId(bindRow.getUserId());
        stateRow.setCreatedAt(now);
        stateRow.setExpiresAt(expiresAt);
        oauthStateMapper.insert(stateRow);
        return buildAuthorizeUrl(oauth.config(), state);
    }

    @Override
    public BindResult completeOAuth(String state, String code, String error) {
        if (state == null || state.isBlank()) {
            throw new IllegalArgumentException("授权回调缺少 state，请回到飞书重新发送 /bind 获取新链接");
        }
        UserTokenOAuthState row = oauthStateMapper.selectOne(new QueryWrapper<UserTokenOAuthState>()
                .eq("state_hash", sha256(state.trim())));
        LocalDateTime now = now();
        if (row == null || row.getUsedAt() != null || row.getExpiresAt() == null
                || !row.getExpiresAt().isAfter(now)) {
            throw new IllegalArgumentException("授权请求无效或已过期，请回到飞书重新发送 /bind 获取新链接");
        }
        int consumedState = oauthStateMapper.update(null, new UpdateWrapper<UserTokenOAuthState>()
                .eq("id", row.getId())
                .isNull("used_at")
                .gt("expires_at", now)
                .set("used_at", now));
        if (consumedState == 0) {
            throw new IllegalArgumentException("授权请求无效或已过期，请回到飞书重新发送 /bind 获取新链接");
        }
        if (error != null && !error.isBlank()) {
            log.warn("来源 {} 的 OAuth 授权未完成（provider returned error）", row.getSourceKey());
            throw new IllegalArgumentException("授权未完成，请重新发起绑定");
        }
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("授权回调缺少授权码，请重新发起绑定");
        }
        SourceConnection connection = connectionService.findConnection(row.getSourceKey())
                .orElseThrow(() -> new IllegalArgumentException("来源不存在或已下线"));
        if (!SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(connection.getIdentityMode())) {
            throw new IllegalArgumentException("该系统未启用个人令牌模式，请联系管理员");
        }
        OAuthResolution oauth = inspectOAuthConfig(row.getSourceKey());
        if (oauth.config() == null) {
            throw new IllegalArgumentException(oauth.error() != null ? oauth.error()
                    : "OAuth 授权配置不可用，请联系管理员");
        }
        OAuthTokenClient.TokenResponse tokens = oauthTokenClient.exchange(oauth.config(), code.trim(),
                oauthRedirectUri(), row.getSourceKey());
        String backendUsername;
        try {
            backendUsername = verifier.verify(connection, tokens.accessToken());
        } catch (UserTokenVerificationException e) {
            log.warn("来源 {} 的 OAuth 授权令牌校验失败：{} ({})",
                    row.getSourceKey(), e.getMessage(), e.kind());
            if (e.kind() != UserTokenVerificationException.Kind.TOKEN_INVALID) {
                throw e;
            }
            throw new UserTokenVerificationException("授权令牌校验失败，请重新发起绑定",
                    UserTokenVerificationException.Kind.TOKEN_INVALID);
        }
        int consumedBind = bindCodeMapper.update(null, new UpdateWrapper<UserTokenBindCode>()
                .eq("id", row.getBindCodeId())
                .isNull("used_at")
                .gt("expires_at", now)
                .set("used_at", now));
        if (consumedBind == 0) {
            throw new IllegalArgumentException("绑定链接已使用或已过期，请在飞书重新发送 /bind 获取新的链接");
        }
        saveBoundToken(row.getSourceKey(), row.getUserId(), tokens.accessToken(),
                tokens.refreshToken(), backendUsername, now);
        log.info("用户 {} 已通过 OAuth 绑定来源 {} 的令牌（后台用户名 {}）",
                row.getUserId(), row.getSourceKey(), backendUsername);
        return new BindResult(row.getSourceKey(), backendUsername, STATUS_ACTIVE, now);
    }

    private String buildAuthorizeUrl(OAuthClientConfig config, String state) {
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

    private String oauthRedirectUri() {
        return publicBaseUrl() + "/api/v1/user-tokens/oauth/callback";
    }

    private String publicBaseUrl() {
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

    private OAuthResolution inspectOAuthForBind(String sourceKey) {
        SourceConnection connection = connectionService.findConnection(sourceKey).orElse(null);
        if (connection == null
                || !SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(connection.getIdentityMode())
                || !hasVerifyConfig(connection)) {
            return OAuthResolution.none();
        }
        return inspectOAuthConfig(sourceKey);
    }

    private OAuthResolution inspectOAuthConfig(String sourceKey) {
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

    private record OAuthResolution(OAuthClientConfig config, String error) {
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

    private static boolean hasVerifyConfig(SourceConnection connection) {
        return connection.getUserTokenVerifyUrl() != null && !connection.getUserTokenVerifyUrl().isBlank()
                && connection.getUserTokenUsernameJsonPath() != null
                && !connection.getUserTokenUsernameJsonPath().isBlank();
    }

    private void saveBoundToken(String sourceKey, Long userId, String accessToken, String refreshToken,
                                String backendUsername, LocalDateTime now) {
        String cipher = encryption.encrypt(accessToken, CredentialAad.userToken(sourceKey, userId));
        String refreshCipher = refreshToken == null || refreshToken.isBlank() ? null
                : encryption.encrypt(refreshToken, CredentialAad.userRefreshToken(sourceKey, userId));
        UserToken existing = findToken(sourceKey, userId);
        if (existing == null) {
            UserToken created = new UserToken();
            created.setSourceKey(sourceKey);
            created.setUserId(userId);
            created.setTokenCiphertext(cipher);
            created.setRefreshTokenCiphertext(refreshCipher);
            created.setBackendUsername(backendUsername);
            created.setStatus(STATUS_ACTIVE);
            created.setStatusReason(null);
            created.setVerifiedAt(now);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            tokenMapper.insert(created);
        } else {
            existing.setTokenCiphertext(cipher);
            existing.setRefreshTokenCiphertext(refreshCipher);
            existing.setBackendUsername(backendUsername);
            existing.setStatus(STATUS_ACTIVE);
            existing.setStatusReason(null);
            existing.setVerifiedAt(now);
            existing.setUpdatedAt(now);
            tokenMapper.updateById(existing);
        }
    }

    @Override
    public Resolution resolveForInvocation(String sourceKey, Long userId) {
        if (sourceKey == null || sourceKey.isBlank() || userId == null) {
            return Resolution.missing();
        }
        UserToken row = findToken(sourceKey, userId);
        if (row == null) {
            return Resolution.missing();
        }
        if (!STATUS_ACTIVE.equals(row.getStatus())) {
            return Resolution.invalid(row.getStatusReason());
        }
        String cipher = row.getTokenCiphertext();
        if (cipher == null || cipher.isBlank()) {
            return Resolution.invalid("令牌为空");
        }
        try {
            String token = encryption.decrypt(cipher, CredentialAad.userToken(sourceKey, userId));
            if (token == null || token.isBlank()) {
                return Resolution.invalid("令牌为空");
            }
            return Resolution.active(token, row.getBackendUsername());
        } catch (Exception e) {
            log.warn("来源 {} 用户 {} 的个人令牌无法解密：{}", sourceKey, userId,
                    e.getClass().getSimpleName());
            return Resolution.invalid("令牌无法解密");
        }
    }

    @Override
    public void markInvalid(String sourceKey, Long userId, String failedToken, String reason) {
        if (sourceKey == null || sourceKey.isBlank() || userId == null) {
            return;
        }
        UserToken row = findToken(sourceKey, userId);
        if (row == null || !STATUS_ACTIVE.equals(row.getStatus())) {
            return;
        }
        if (failedToken != null && row.getTokenCiphertext() != null) {
            try {
                String current = encryption.decrypt(row.getTokenCiphertext(),
                        CredentialAad.userToken(sourceKey, userId));
                if (!failedToken.equals(current)) {
                    return;
                }
            } catch (Exception e) {
                log.warn("来源 {} 用户 {} 的令牌解密失败，无法比对失败令牌：{}",
                        sourceKey, userId, e.getClass().getSimpleName());
                tokenMapper.update(null, new UpdateWrapper<UserToken>()
                        .eq("id", row.getId())
                        .set("status", STATUS_INVALID)
                        .set("status_reason", "令牌无法解密"));
                return;
            }
        }
        UpdateWrapper<UserToken> update = new UpdateWrapper<UserToken>()
                .eq("id", row.getId())
                .set("status", STATUS_INVALID)
                .set("status_reason", truncateReason(reason))
                .set("token_ciphertext", null)
                .set("refresh_token_ciphertext", null)
                .set("updated_at", now());
        if (row.getTokenCiphertext() != null) {
            update.eq("token_ciphertext", row.getTokenCiphertext());
        }
        int updated = tokenMapper.update(null, update);
        if (updated > 0) {
            log.warn("来源 {} 用户 {} 的个人令牌已标记失效：{}", sourceKey, userId, reason);
        }
    }

    @Override
    public PageResult<BindingView> page(String sourceKey, Long userId, PageQuery page, String keyword, String status) {
        QueryWrapper<UserToken> query = new QueryWrapper<>();
        if (sourceKey != null && !sourceKey.isBlank()) {
            query.eq("source_key", sourceKey.trim());
        }
        if (userId != null) {
            query.eq("user_id", userId);
        }
        if (status != null && !status.isBlank()) {
            String normalizedStatus = status.strip();
            if (!STATUS_ACTIVE.equals(normalizedStatus) && !STATUS_INVALID.equals(normalizedStatus)) {
                throw new IllegalArgumentException("status 只能是 ACTIVE 或 INVALID");
            }
            query.eq("status", normalizedStatus);
        }
        String k = QueryKeywords.normalized(keyword);
        if (!k.isEmpty()) {
            String like = QueryKeywords.likePattern(k.toLowerCase());
            Long uid = QueryKeywords.parseId(k);
            query.and(w -> {
                w.apply("LOWER(source_key) LIKE {0}", like)
                        .or().apply("LOWER(backend_username) LIKE {0}", like)
                        .or().apply("user_id IN (SELECT id FROM app_user WHERE LOWER(username) LIKE {0})", like);
                if (uid != null) {
                    w.or().eq("user_id", uid);
                }
            });
        }
        long total = QueryKeywords.countOf(tokenMapper.selectCount(query));
        if (total == 0) {
            return PageResult.of(List.of(), 0, page);
        }
        query.orderByAsc("source_key", "user_id").last(page.limitClause());
        List<UserToken> rows = tokenMapper.selectList(query);
        Map<Long, String> usernames = new LinkedHashMap<>();
        List<Long> userIds = rows.stream().map(UserToken::getUserId).distinct().toList();
        if (!userIds.isEmpty()) {
            List<AppUser> users = appUserMapper.selectBatchIds(userIds);
            if (users != null) {
                usernames = users.stream().collect(Collectors.toMap(
                        AppUser::getId, AppUser::getUsername, (a, b) -> a));
            }
        }
        Map<Long, String> finalUsernames = usernames;
        List<BindingView> items = rows.stream().map(row -> new BindingView(row.getId(), row.getSourceKey(),
                row.getUserId(), finalUsernames.get(row.getUserId()), row.getBackendUsername(), row.getStatus(),
                row.getStatusReason(), row.getVerifiedAt(), row.getCreatedAt(), row.getUpdatedAt())).toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public boolean revoke(String sourceKey, Long userId) {
        if (sourceKey == null || sourceKey.isBlank() || userId == null) {
            return false;
        }
        UserToken row = findToken(sourceKey, userId);
        if (row == null) {
            return false;
        }
        tokenMapper.update(null, new UpdateWrapper<UserToken>()
                .eq("id", row.getId())
                .set("status", STATUS_INVALID)
                .set("status_reason", "管理员已撤销")
                .set("token_ciphertext", null)
                .set("refresh_token_ciphertext", null)
                .set("updated_at", now()));
        log.info("管理员撤销了来源 {} 用户 {} 的个人令牌", sourceKey, userId);
        return true;
    }

    @Override
    public List<String> listBindableSources() {
        List<ToolSource> active = toolSourceMapper.selectList(new QueryWrapper<ToolSource>()
                .eq("enabled", 1)
                .ne("status", ToolSource.STATUS_RETIRED)
                .orderByAsc("source_key"));
        return active.stream()
                .map(ToolSource::getSourceKey)
                .filter(key -> connectionService.findConnection(key)
                        .map(c -> SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(c.getIdentityMode()))
                        .orElse(false))
                .toList();
    }

    private UserTokenBindCode requireUsableCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("绑定链接无效，请在飞书重新发送 /bind 获取新的链接");
        }
        UserTokenBindCode row = bindCodeMapper.selectOne(new QueryWrapper<UserTokenBindCode>()
                .eq("code_hash", sha256(code.trim())));
        LocalDateTime now = now();
        if (row == null || row.getUsedAt() != null || row.getExpiresAt() == null
                || !row.getExpiresAt().isAfter(now)) {
            throw new IllegalArgumentException("绑定链接无效或已过期，请在飞书重新发送 /bind 获取新的链接");
        }
        return row;
    }

    private UserToken findToken(String sourceKey, Long userId) {
        return tokenMapper.selectOne(new QueryWrapper<UserToken>()
                .eq("source_key", sourceKey).eq("user_id", userId));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private static String randomCode() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String truncateReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "令牌失效";
        }
        return reason.length() <= MAX_REASON_LENGTH ? reason : reason.substring(0, MAX_REASON_LENGTH);
    }
}
