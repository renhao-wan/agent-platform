package io.github.renhaowan.platform.gateway.usertoken.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenProperties;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenVerifier;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserToken;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenBindCode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 绑定用例：一次性绑定链接、绑定码展示与提交个人令牌。 */
@Slf4j
@Service
public class UserTokenBindingService {

    private final SourceConnectionService connectionService;
    private final UserTokenStore store;
    private final AppUserMapper appUserMapper;
    private final ToolSourceMapper toolSourceMapper;
    private final UserTokenVerifier verifier;
    private final UserTokenProperties properties;
    private final UserTokenOAuthSupport oauthSupport;

    public UserTokenBindingService(SourceConnectionService connectionService,
                                   UserTokenStore store,
                                   AppUserMapper appUserMapper,
                                   ToolSourceMapper toolSourceMapper,
                                   UserTokenVerifier verifier,
                                   UserTokenProperties properties,
                                   UserTokenOAuthSupport oauthSupport) {
        this.connectionService = connectionService;
        this.store = store;
        this.appUserMapper = appUserMapper;
        this.toolSourceMapper = toolSourceMapper;
        this.verifier = verifier;
        this.properties = properties;
        this.oauthSupport = oauthSupport;
    }

    public String issueBindLink(String sourceKey, Long userId) {
        if (userId == null) {
            throw new IllegalArgumentException("缺少平台用户");
        }
        String key = sourceKey == null || sourceKey.isBlank() ? pickBindableSource() : sourceKey.trim();
        SourceConnection connection = connectionService.findConnection(key)
                .orElseThrow(() -> new IllegalArgumentException("系统 " + key + " 未配置连接信息"));
        if (!UserTokenSupport.isPerUserToken(connection)) {
            throw new IllegalArgumentException("系统 " + key + " 未启用个人令牌模式，请联系管理员");
        }
        if (!UserTokenSupport.hasVerifyConfig(connection)) {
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

        String code = UserTokenSupport.randomCode();
        LocalDateTime now = store.now();
        String baseUrl = oauthSupport.publicBaseUrl();
        store.replaceBindCode(key, userId, code, now, properties.getBindCodeTtlSeconds());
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

    public UserTokenService.BindCodeView inspectBindCode(String code) {
        UserTokenBindCode row = store.requireUsableBindCode(code);
        AppUser user = appUserMapper.selectById(row.getUserId());
        UserToken existing = store.findToken(row.getSourceKey(), row.getUserId());
        UserTokenOAuthSupport.OAuthResolution oauth = oauthSupport.inspectOAuthForBind(row.getSourceKey());
        return new UserTokenService.BindCodeView(row.getSourceKey(),
                user == null ? null : user.getUsername(),
                existing == null ? null : existing.getBackendUsername(),
                existing == null ? null : existing.getStatus(),
                row.getExpiresAt(),
                oauth.config() != null, oauth.error());
    }

    public UserTokenService.BindResult bind(String code, String token) {
        String trimmedToken = token == null ? "" : token.strip();
        if (trimmedToken.isEmpty()) {
            throw new IllegalArgumentException("个人令牌不能为空");
        }
        if (trimmedToken.length() > UserTokenSupport.MAX_TOKEN_LENGTH) {
            throw new IllegalArgumentException("个人令牌过长");
        }
        UserTokenBindCode row = store.requireUsableBindCode(code);
        SourceConnection connection = connectionService.findConnection(row.getSourceKey())
                .orElseThrow(() -> new IllegalArgumentException("来源不存在或已下线"));
        if (!UserTokenSupport.isPerUserToken(connection)) {
            throw new IllegalArgumentException("该系统未启用个人令牌模式，请联系管理员");
        }
        String backendUsername = verifier.verify(connection, trimmedToken);

        LocalDateTime now = store.now();
        store.commitBoundToken(row.getId(), row.getSourceKey(), row.getUserId(),
                trimmedToken, null, backendUsername, now);
        log.info("用户 {} 已绑定来源 {} 的个人令牌（后台用户名 {}）",
                row.getUserId(), row.getSourceKey(), backendUsername);
        return new UserTokenService.BindResult(row.getSourceKey(), backendUsername,
                UserTokenService.STATUS_ACTIVE, now);
    }

    public List<String> listBindableSources() {
        List<ToolSource> active = toolSourceMapper.selectList(new QueryWrapper<ToolSource>()
                .eq("enabled", 1)
                .ne("status", ToolSource.STATUS_RETIRED)
                .orderByAsc("source_key"));
        return active.stream()
                .map(ToolSource::getSourceKey)
                .filter(key -> connectionService.findConnection(key)
                        .map(UserTokenSupport::isPerUserToken)
                        .orElse(false))
                .toList();
    }
}
