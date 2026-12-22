package io.github.renhaowan.platform.gateway.usertoken.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.usertoken.OAuthClientConfig;
import io.github.renhaowan.platform.gateway.usertoken.OAuthTokenClient;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenProperties;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenVerificationException;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenVerifier;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenBindCode;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenOAuthState;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenOAuthStateMapper;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** OAuth 授权用例：发起一次性 state 与回调换取、校验并保存个人令牌。 */
@Slf4j
@Service
public class UserTokenOAuthService {

    private final SourceConnectionService connectionService;
    private final UserTokenStore store;
    private final UserTokenOAuthStateMapper oauthStateMapper;
    private final UserTokenVerifier verifier;
    private final OAuthTokenClient oauthTokenClient;
    private final UserTokenProperties properties;
    private final UserTokenOAuthSupport oauthSupport;

    public UserTokenOAuthService(SourceConnectionService connectionService,
                                 UserTokenStore store,
                                 UserTokenOAuthStateMapper oauthStateMapper,
                                 UserTokenVerifier verifier,
                                 OAuthTokenClient oauthTokenClient,
                                 UserTokenProperties properties,
                                 UserTokenOAuthSupport oauthSupport) {
        this.connectionService = connectionService;
        this.store = store;
        this.oauthStateMapper = oauthStateMapper;
        this.verifier = verifier;
        this.oauthTokenClient = oauthTokenClient;
        this.properties = properties;
        this.oauthSupport = oauthSupport;
    }

    @Transactional
    public String startOAuth(String bindCode) {
        UserTokenBindCode bindRow = store.requireUsableBindCode(bindCode);
        SourceConnection connection = connectionService.findConnection(bindRow.getSourceKey())
                .orElseThrow(() -> new IllegalArgumentException("来源不存在或已下线"));
        if (!UserTokenSupport.isPerUserToken(connection)) {
            throw new IllegalArgumentException("该系统未启用个人令牌模式，请联系管理员");
        }
        UserTokenOAuthSupport.OAuthResolution oauth = oauthSupport.inspectOAuthConfig(bindRow.getSourceKey());
        if (oauth.config() == null) {
            throw new IllegalArgumentException(oauth.error() != null ? oauth.error()
                    : "该系统未配置 OAuth 授权登录，请直接粘贴个人令牌");
        }
        String state = UserTokenSupport.randomCode();
        LocalDateTime now = store.now();
        LocalDateTime expiresAt = bindRow.getExpiresAt() == null
                || !bindRow.getExpiresAt().isAfter(now) ? now.plusSeconds(properties.getBindCodeTtlSeconds())
                : bindRow.getExpiresAt();
        oauthStateMapper.delete(new QueryWrapper<UserTokenOAuthState>()
                .eq("source_key", bindRow.getSourceKey())
                .eq("user_id", bindRow.getUserId())
                .isNull("used_at"));
        UserTokenOAuthState stateRow = new UserTokenOAuthState();
        stateRow.setStateHash(UserTokenSupport.sha256(state));
        stateRow.setBindCodeId(bindRow.getId());
        stateRow.setSourceKey(bindRow.getSourceKey());
        stateRow.setUserId(bindRow.getUserId());
        stateRow.setCreatedAt(now);
        stateRow.setExpiresAt(expiresAt);
        oauthStateMapper.insert(stateRow);
        return oauthSupport.buildAuthorizeUrl(oauth.config(), state);
    }

    public UserTokenService.BindResult completeOAuth(String state, String code, String error) {
        if (state == null || state.isBlank()) {
            throw new IllegalArgumentException("授权回调缺少 state，请回到飞书重新发送 /bind 获取新链接");
        }
        UserTokenOAuthState row = oauthStateMapper.selectOne(new QueryWrapper<UserTokenOAuthState>()
                .eq("state_hash", UserTokenSupport.sha256(state.trim())));
        LocalDateTime now = store.now();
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
        if (!UserTokenSupport.isPerUserToken(connection)) {
            throw new IllegalArgumentException("该系统未启用个人令牌模式，请联系管理员");
        }
        UserTokenOAuthSupport.OAuthResolution oauth = oauthSupport.inspectOAuthConfig(row.getSourceKey());
        if (oauth.config() == null) {
            throw new IllegalArgumentException(oauth.error() != null ? oauth.error()
                    : "OAuth 授权配置不可用，请联系管理员");
        }
        OAuthTokenClient.TokenResponse tokens = oauthTokenClient.exchange(oauth.config(), code.trim(),
                oauthSupport.oauthRedirectUri(), row.getSourceKey());
        String backendUsername = verifyOAuthToken(row.getSourceKey(), connection, tokens.accessToken());
        store.commitBoundToken(row.getBindCodeId(), row.getSourceKey(), row.getUserId(),
                tokens.accessToken(), tokens.refreshToken(), backendUsername, now);
        log.info("用户 {} 已通过 OAuth 绑定来源 {} 的令牌（后台用户名 {}）",
                row.getUserId(), row.getSourceKey(), backendUsername);
        return new UserTokenService.BindResult(row.getSourceKey(), backendUsername,
                UserTokenService.STATUS_ACTIVE, now);
    }

    private String verifyOAuthToken(String sourceKey, SourceConnection connection, String accessToken) {
        try {
            return verifier.verify(connection, accessToken);
        } catch (UserTokenVerificationException e) {
            log.warn("来源 {} 的 OAuth 授权令牌校验失败：{} ({})",
                    sourceKey, e.getMessage(), e.kind());
            if (e.kind() != UserTokenVerificationException.Kind.TOKEN_INVALID) {
                throw e;
            }
            throw new UserTokenVerificationException("授权令牌校验失败，请重新发起绑定",
                    UserTokenVerificationException.Kind.TOKEN_INVALID);
        }
    }
}
