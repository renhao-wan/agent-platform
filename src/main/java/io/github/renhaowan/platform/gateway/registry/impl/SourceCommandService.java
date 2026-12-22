package io.github.renhaowan.platform.gateway.registry.impl;

import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.registry.SourceConflictException;
import io.github.renhaowan.platform.gateway.registry.SourceRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 来源管理命令：新建、编辑（含连接与凭证协调）与下线。 */
@Slf4j
@Service
public class SourceCommandService {

    private final ToolSourceMapper sourceMapper;
    private final SourceConnectionService connectionService;
    private final SourceCredentialCoordinator credentials;
    private final SourceLifecycleService lifecycle;

    public SourceCommandService(ToolSourceMapper sourceMapper,
                                SourceConnectionService connectionService,
                                SourceCredentialCoordinator credentials,
                                SourceLifecycleService lifecycle) {
        this.sourceMapper = sourceMapper;
        this.connectionService = connectionService;
        this.credentials = credentials;
        this.lifecycle = lifecycle;
    }

    @Transactional
    public ToolSource create(SourceRegistryService.SourceCommand command) {
        validateCommand(command);
        if (sourceMapper.selectById(command.sourceKey()) != null) {
            throw new SourceConflictException("来源已存在：" + command.sourceKey());
        }
        if (command.identityMode() == null || command.identityMode().isBlank()) {
            throw new IllegalArgumentException("新建来源必须显式选择用户身份模式");
        }
        String identityMode = SourceConfigSupport.normalizeIdentityMode(command.identityMode());
        String headerName = SourceConfigSupport.normalizeHeaderName(command.onBehalfHeaderName());
        String fetchMode = SourceConfigSupport.normalizeFetchMode(command.contractFetchMode());
        boolean perUserToken = SourceConfigSupport.isPerUserTokenMode(identityMode);
        if (perUserToken && SourceConnectionService.FETCH_REUSE.equals(fetchMode)) {
            throw new IllegalArgumentException("每用户令牌模式的契约拉取认证只能是 none 或 dedicated");
        }
        SourceCredentialCoordinator.PreparedCredential invoke;
        if (perUserToken) {
            if (command.invokeCredential() != null) {
                throw new IllegalArgumentException("每用户令牌模式使用用户个人令牌，不配置来源连接凭证");
            }
            invoke = null;
        } else {
            invoke = credentials.prepare(command.invokeCredential(), "连接凭证", null);
        }
        SourceCredentialCoordinator.PreparedCredential fetch =
                SourceConnectionService.FETCH_DEDICATED.equals(fetchMode)
                        ? credentials.prepare(command.contractFetchCredential(), "契约拉取凭证", null)
                        : null;
        SourceCredentialCoordinator.PreparedCredential oauth =
                credentials.prepareOAuthForCreate(command.oauthClient(), perUserToken);

        SourceConnection connection = new SourceConnection();
        connection.setSourceKey(command.sourceKey());
        connection.setIdentityMode(identityMode);
        connection.setOnBehalfHeaderName(headerName);
        connection.setContractFetchMode(fetchMode);
        applyUserTokenConfig(connection, command, perUserToken);

        ToolSource source = lifecycle.newSource(command.sourceKey(), command.contractUrl(), command.baseUrl(),
                ToolSource.ORIGIN_ADMIN);
        source.setEnabled(command.enabled() == null || command.enabled() ? 1 : 0);
        if (source.getEnabled() == 0) {
            source.setStatus(ToolSource.STATUS_RETIRED);
        }
        try {
            sourceMapper.insert(source);
        } catch (DuplicateKeyException e) {
            throw new SourceConflictException("来源写入失败（可能已被并发创建）：" + command.sourceKey());
        } catch (RuntimeException e) {
            log.error("来源 {} 写入失败", command.sourceKey(), e);
            throw e;
        }

        connectionService.saveConnection(connection);
        if (invoke != null) {
            credentials.save(source.getSourceKey(), SourceConnectionService.PURPOSE_INVOKE, invoke);
        }
        if (fetch != null) {
            credentials.save(source.getSourceKey(), SourceConnectionService.PURPOSE_CONTRACT_FETCH, fetch);
        }
        if (oauth != null) {
            credentials.save(source.getSourceKey(), SourceConnectionService.PURPOSE_OAUTH_CLIENT, oauth);
        }
        log.info("管理端新增来源 {} -> {}", source.getSourceKey(), source.getContractUrl());
        return source;
    }

    @Transactional
    public Optional<ToolSource> update(String sourceKey, SourceRegistryService.SourceCommand command) {
        ToolSource source = sourceMapper.selectById(sourceKey);
        if (source == null) {
            return Optional.empty();
        }
        if (command == null || command.contractUrl() == null || command.contractUrl().isBlank()) {
            throw new IllegalArgumentException("contractUrl 不能为空");
        }
        SourceConfigSupport.validateUrl(command.contractUrl());
        source.setContractUrl(command.contractUrl().trim());
        source.setBaseUrl(command.baseUrl() == null ? source.getBaseUrl()
                : SourceConfigSupport.blankToNull(command.baseUrl()));
        source.setOrigin(ToolSource.ORIGIN_ADMIN);
        if (command.enabled() != null && !command.enabled()) {
            // 停用与下线同义：只置 enabled=0 只能阻止后续对账，已下发的工具仍会留在模型清单里
            lifecycle.retireRow(source);
        } else {
            if (command.enabled() != null) {
                source.setEnabled(1);
                if (ToolSource.STATUS_RETIRED.equals(source.getStatus())) {
                    source.setStatus(ToolSource.STATUS_PENDING);
                }
            }
            lifecycle.updateQuietly(source);
        }

        SourceConnection connection = connectionService.findConnection(sourceKey)
                .orElseGet(() -> SourceConnection.defaultFor(sourceKey));
        String previousIdentityMode = connection.getIdentityMode();
        String identityMode = command.identityMode() == null
                ? (connection.getIdentityMode() == null
                ? SourceConnectionService.IDENTITY_DELEGATION_HEADER : connection.getIdentityMode())
                : SourceConfigSupport.normalizeIdentityMode(command.identityMode());
        boolean perUserToken = SourceConfigSupport.isPerUserTokenMode(identityMode);
        if (perUserToken && command.invokeCredential() != null) {
            throw new IllegalArgumentException("每用户令牌模式使用用户个人令牌，不配置来源连接凭证");
        }
        if (!perUserToken && SourceConfigSupport.isPerUserTokenMode(previousIdentityMode)
                && command.invokeCredential() == null) {
            throw new IllegalArgumentException("从每用户令牌模式切回时必须重新配置连接凭证");
        }
        connection.setIdentityMode(identityMode);
        if (command.onBehalfHeaderName() != null) {
            connection.setOnBehalfHeaderName(
                    SourceConfigSupport.normalizeHeaderName(command.onBehalfHeaderName()));
        }
        String fetchMode = command.contractFetchMode() == null
                ? connection.getContractFetchMode()
                : SourceConfigSupport.normalizeFetchMode(command.contractFetchMode());
        if (perUserToken && SourceConnectionService.FETCH_REUSE.equals(fetchMode)) {
            throw new IllegalArgumentException("每用户令牌模式的契约拉取认证只能是 none 或 dedicated");
        }
        connection.setContractFetchMode(fetchMode);
        applyUserTokenConfig(connection, command, perUserToken);

        SourceCredentialCoordinator.PreparedCredential oauthToSave = null;
        boolean deleteOAuth = false;
        if (!perUserToken) {
            if (command.oauthClient() != null && !credentials.isBlankOAuth(command.oauthClient())) {
                throw new IllegalArgumentException("只有每用户令牌模式可配置 OAuth 授权登录");
            }
            deleteOAuth = true;
        } else if (command.oauthClient() != null) {
            if (credentials.isBlankOAuth(command.oauthClient())) {
                deleteOAuth = true;
            } else {
                oauthToSave = credentials.prepareOAuthClient(command.oauthClient(),
                        credentials.summaryOrNull(sourceKey, SourceConnectionService.PURPOSE_OAUTH_CLIENT));
            }
        }
        connectionService.saveConnection(connection);

        if (perUserToken) {
            // 每用户令牌替代来源连接凭证，切到该模式时清掉旧的来源连接凭证
            connectionService.deleteCredential(sourceKey, SourceConnectionService.PURPOSE_INVOKE);
        } else if (command.invokeCredential() != null) {
            SourceConnectionService.CredentialSummary invokePrev =
                    credentials.summaryOrNull(sourceKey, SourceConnectionService.PURPOSE_INVOKE);
            SourceCredentialCoordinator.PreparedCredential invoke = credentials.prepare(
                    command.invokeCredential(), "连接凭证", invokePrev);
            credentials.save(sourceKey, SourceConnectionService.PURPOSE_INVOKE, invoke);
        }
        if (deleteOAuth) {
            connectionService.deleteCredential(sourceKey, SourceConnectionService.PURPOSE_OAUTH_CLIENT);
        } else if (oauthToSave != null) {
            credentials.save(sourceKey, SourceConnectionService.PURPOSE_OAUTH_CLIENT, oauthToSave);
        }

        SourceConnectionService.CredentialSummary fetchPrev =
                credentials.summaryOrNull(sourceKey, SourceConnectionService.PURPOSE_CONTRACT_FETCH);
        if (SourceConnectionService.FETCH_DEDICATED.equals(fetchMode)) {
            boolean fetchCredentialProvided = command.contractFetchCredential() != null;
            if (fetchPrev == null && !fetchCredentialProvided) {
                throw new IllegalArgumentException("契约拉取认证为 dedicated 时必须配置契约拉取凭证");
            }
            if (fetchCredentialProvided) {
                SourceCredentialCoordinator.PreparedCredential fetch = credentials.prepare(
                        command.contractFetchCredential(), "契约拉取凭证", fetchPrev);
                credentials.save(sourceKey, SourceConnectionService.PURPOSE_CONTRACT_FETCH, fetch);
            }
        } else if (command.contractFetchCredential() != null) {
            throw new IllegalArgumentException("只有契约拉取认证为 dedicated 时才可配置独立拉取凭证");
        } else {
            connectionService.deleteCredential(sourceKey, SourceConnectionService.PURPOSE_CONTRACT_FETCH);
        }

        log.info("管理端更新来源 {} -> {}", sourceKey, source.getContractUrl());
        return Optional.of(source);
    }

    @Transactional
    public boolean retire(String sourceKey) {
        ToolSource source = sourceMapper.selectById(sourceKey);
        if (source == null) {
            return false;
        }
        if (ToolSource.ORIGIN_CONFIG.equals(source.getOrigin())) {
            throw new SourceConflictException(
                    "来源 " + sourceKey + " 由配置文件管理，请在 platform.gateway.sources 中移除");
        }
        lifecycle.retireRow(source);
        return true;
    }

    private static void validateCommand(SourceRegistryService.SourceCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        SourceConfigSupport.validateKey(command.sourceKey(), "sourceKey");
        if (command.contractUrl() == null || command.contractUrl().isBlank()) {
            throw new IllegalArgumentException("contractUrl 不能为空");
        }
        SourceConfigSupport.validateUrl(command.contractUrl());
    }

    /** 每用户令牌模式的注入头名、前缀与绑定校验配置；非该模式不校验也不覆盖已有值。 */
    private static void applyUserTokenConfig(SourceConnection connection,
                                             SourceRegistryService.SourceCommand command,
                                             boolean perUserToken) {
        if (!perUserToken) {
            return;
        }
        String headerName = command.userTokenHeaderName() != null
                ? SourceConfigSupport.normalizeUserTokenHeaderName(command.userTokenHeaderName())
                : SourceConfigSupport.normalizeUserTokenHeaderName(connection.getUserTokenHeaderName());
        String prefix = command.userTokenPrefix() != null
                ? SourceConfigSupport.normalizeUserTokenPrefix(command.userTokenPrefix())
                : SourceConfigSupport.normalizeUserTokenPrefix(connection.getUserTokenPrefix());
        String verifyUrl = command.userTokenVerifyUrl() != null
                ? SourceConfigSupport.blankToNull(command.userTokenVerifyUrl())
                : SourceConfigSupport.blankToNull(connection.getUserTokenVerifyUrl());
        if (verifyUrl == null) {
            throw new IllegalArgumentException("每用户令牌模式必须配置令牌校验地址 userTokenVerifyUrl");
        }
        SourceConfigSupport.validateHttpUrl(verifyUrl, "每用户令牌校验地址");
        String usernamePath = command.userTokenUsernameJsonPath() != null
                ? SourceConfigSupport.blankToNull(command.userTokenUsernameJsonPath())
                : SourceConfigSupport.blankToNull(connection.getUserTokenUsernameJsonPath());
        if (usernamePath == null) {
            throw new IllegalArgumentException("每用户令牌模式必须配置后台用户名 JSON 位置 userTokenUsernameJsonPath");
        }
        if (usernamePath.length() > 255) {
            throw new IllegalArgumentException("后台用户名 JSON 位置不能超过 255 字符");
        }
        connection.setUserTokenHeaderName(headerName);
        connection.setUserTokenPrefix(prefix);
        connection.setUserTokenVerifyUrl(verifyUrl);
        connection.setUserTokenUsernameJsonPath(usernamePath);
    }
}
