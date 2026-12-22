package io.github.renhaowan.platform.gateway.registry.impl;

import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategyRegistry;
import io.github.renhaowan.platform.gateway.registry.SourceRegistryService;
import io.github.renhaowan.platform.gateway.usertoken.OAuthClientConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 来源连接凭证与 OAuth 客户端配置的校验、归一和保存协调。 */
@Component
public class SourceCredentialCoordinator {

    private final SourceConnectionService connectionService;
    private final AuthStrategyRegistry strategyRegistry;

    public SourceCredentialCoordinator(SourceConnectionService connectionService,
                                       AuthStrategyRegistry strategyRegistry) {
        this.connectionService = connectionService;
        this.strategyRegistry = strategyRegistry;
    }

    public PreparedCredential prepare(SourceRegistryService.CredentialCommand command, String label,
                                      SourceConnectionService.CredentialSummary previous) {
        if (command == null) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        if (command.strategyType() == null || command.strategyType().isBlank()) {
            throw new IllegalArgumentException(label + "的策略类型不能为空");
        }
        AuthStrategy strategy = strategyRegistry.find(command.strategyType())
                .filter(AuthStrategy::supportsSourceCredential)
                .orElseThrow(() -> new IllegalArgumentException(label + "不支持的策略类型：" + command.strategyType()
                        + "（当前支持 " + String.join(" / ", strategyRegistry.configurableTypes()) + "）"));
        String strategyType = AuthStrategy.normalizeType(strategy.type());
        // 只有同一策略下已保存过敏感值时才允许编辑时留空保持；切换策略必须重新提供敏感值
        boolean canKeepSecret = previous != null && previous.secretConfigured()
                && strategyType.equals(previous.strategyType());
        AuthStrategy.NormalizedConfig normalized = strategy.normalizeCredentialConfig(
                command.publicConfig(), command.secretConfig(), canKeepSecret, label);
        return new PreparedCredential(strategyType, normalized.publicConfig(), normalized.secretConfig());
    }

    public void save(String sourceKey, String purpose, PreparedCredential credential) {
        connectionService.saveCredential(sourceKey, purpose, credential.strategyType(),
                credential.publicConfig(), credential.secretConfig());
    }

    public SourceConnectionService.CredentialSummary summaryOrNull(String sourceKey, String purpose) {
        // 缺失与损坏都返回 null：编辑时允许管理员重新录入覆盖损坏配置；损坏告警由 inspectCredential 记录
        return connectionService.inspectCredential(sourceKey, purpose).summary();
    }

    public PreparedCredential prepareOAuthForCreate(SourceRegistryService.OAuthClientCommand command,
                                                     boolean perUserToken) {
        if (command == null) {
            return null;
        }
        if (!perUserToken) {
            if (!isBlankOAuth(command)) {
                throw new IllegalArgumentException("只有每用户令牌模式可配置 OAuth 授权登录");
            }
            return null;
        }
        if (isBlankOAuth(command)) {
            return null;
        }
        return prepareOAuthClient(command, null);
    }

    public boolean isBlankOAuth(SourceRegistryService.OAuthClientCommand command) {
        return command == null
                || (SourceConfigSupport.isBlank(command.authorizeUrl())
                && SourceConfigSupport.isBlank(command.tokenUrl())
                && SourceConfigSupport.isBlank(command.clientId())
                && SourceConfigSupport.isBlank(command.clientSecret())
                && SourceConfigSupport.isBlank(command.scope()));
    }

    public PreparedCredential prepareOAuthClient(SourceRegistryService.OAuthClientCommand command,
                                                 SourceConnectionService.CredentialSummary previous) {
        String authorizeUrl = SourceConfigSupport.blankToNull(command.authorizeUrl());
        if (authorizeUrl == null) {
            throw new IllegalArgumentException("OAuth 授权地址 authorizeUrl 不能为空");
        }
        SourceConfigSupport.validateHttpUrl(authorizeUrl, "OAuth 授权地址 authorizeUrl");
        String tokenUrl = SourceConfigSupport.blankToNull(command.tokenUrl());
        if (tokenUrl == null) {
            throw new IllegalArgumentException("OAuth 令牌地址 tokenUrl 不能为空");
        }
        SourceConfigSupport.validateHttpUrl(tokenUrl, "OAuth 令牌地址 tokenUrl");
        String clientId = SourceConfigSupport.blankToNull(command.clientId());
        if (clientId == null) {
            throw new IllegalArgumentException("OAuth Client ID 不能为空");
        }
        String scope = SourceConfigSupport.blankToNull(command.scope());
        Map<String, String> publicConfig = new LinkedHashMap<>();
        publicConfig.put(OAuthClientConfig.CONFIG_AUTHORIZE_URL, authorizeUrl);
        publicConfig.put(OAuthClientConfig.CONFIG_TOKEN_URL, tokenUrl);
        publicConfig.put(OAuthClientConfig.CONFIG_CLIENT_ID, clientId);
        if (scope != null) {
            publicConfig.put(OAuthClientConfig.CONFIG_SCOPE, scope);
        }
        boolean canKeepSecret = previous != null && previous.secretConfigured()
                && OAuthClientConfig.STRATEGY_TYPE.equals(previous.strategyType());
        String clientSecret = command.clientSecret();
        if (clientSecret == null || clientSecret.isBlank()) {
            if (!canKeepSecret) {
                throw new IllegalArgumentException("OAuth Client Secret 不能为空");
            }
            return new PreparedCredential(OAuthClientConfig.STRATEGY_TYPE, publicConfig, null);
        }
        return new PreparedCredential(OAuthClientConfig.STRATEGY_TYPE, publicConfig,
                Map.of(OAuthClientConfig.CONFIG_CLIENT_SECRET, clientSecret));
    }

    public record PreparedCredential(String strategyType, Map<String, String> publicConfig,
                                     Map<String, String> secretConfig) {
    }
}
