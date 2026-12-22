package io.github.renhaowan.platform.gateway.registry.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.gateway.GatewayProperties;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.SourceCredentialChangedEvent;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.FormLoginTokenAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.NoneAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.StaticHeaderAuthStrategy;
import io.github.renhaowan.platform.gateway.registry.SourceConflictException;
import io.github.renhaowan.platform.gateway.registry.SourceRegistryService;
import io.github.renhaowan.platform.gateway.registry.ToolCatalogChangedEvent;
import io.github.renhaowan.platform.gateway.registry.ToolRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import io.github.renhaowan.platform.gateway.usertoken.OAuthClientConfig;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 来源注册表实现：配置文件只做种子，数据库是运行时的来源清单。 */
@Slf4j
@Service
public class SourceRegistryServiceImpl implements SourceRegistryService {

    private static final Set<String> SUPPORTED_STRATEGIES = Set.of(
            NoneAuthStrategy.TYPE, StaticHeaderAuthStrategy.TYPE, FormLoginTokenAuthStrategy.TYPE);
    private static final Set<String> SUPPORTED_IDENTITY_MODES = Set.of(
            SourceConnectionService.IDENTITY_DELEGATION_HEADER,
            SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT,
            SourceConnectionService.IDENTITY_PER_USER_TOKEN);
    private static final Set<String> SUPPORTED_FETCH_MODES = Set.of(
            SourceConnectionService.FETCH_NONE,
            SourceConnectionService.FETCH_REUSE,
            SourceConnectionService.FETCH_DEDICATED);

    private final GatewayProperties gatewayProperties;
    private final AgentProperties agentProperties;
    private final ToolSourceMapper sourceMapper;
    private final ToolRegistryService registryService;
    private final SourceConnectionService connectionService;
    private final ApplicationEventPublisher events;

    public SourceRegistryServiceImpl(GatewayProperties gatewayProperties, AgentProperties agentProperties,
                                     ToolSourceMapper sourceMapper, ToolRegistryService registryService,
                                     SourceConnectionService connectionService,
                                     ApplicationEventPublisher events) {
        this.gatewayProperties = gatewayProperties;
        this.agentProperties = agentProperties;
        this.sourceMapper = sourceMapper;
        this.registryService = registryService;
        this.connectionService = connectionService;
        this.events = events;
    }

    @Override
    public void seedFromConfig() {
        Map<String, GatewayProperties.Source> configured = validateConfigured();
        List<ToolSource> existing;
        try {
            existing = sourceMapper.selectList(new QueryWrapper<ToolSource>().orderByAsc("source_key"));
        } catch (Exception e) {
            // 数据库不可用不阻断启动：后续对账同样会失败并保留 last-known-good
            log.warn("读取来源注册表失败，跳过本次配置种子：{}", e.toString());
            return;
        }

        Map<String, ToolSource> existingByKey = new LinkedHashMap<>();
        existing.forEach(source -> existingByKey.put(source.getSourceKey(), source));

        for (Map.Entry<String, GatewayProperties.Source> entry : configured.entrySet()) {
            GatewayProperties.Source spec = entry.getValue();
            ToolSource row = existingByKey.get(entry.getKey());
            if (row == null) {
                try {
                    sourceMapper.insert(newSource(spec.getId(), spec.getUrl(), spec.getBaseUrl(),
                            ToolSource.ORIGIN_CONFIG));
                } catch (Exception e) {
                    log.warn("写入配置来源 {} 失败：{}", entry.getKey(), e.toString());
                }
            } else if (ToolSource.ORIGIN_CONFIG.equals(row.getOrigin())) {
                row.setContractUrl(spec.getUrl());
                row.setBaseUrl(blankToNull(spec.getBaseUrl()));
                row.setEnabled(1);
                if (ToolSource.STATUS_RETIRED.equals(row.getStatus())) {
                    row.setStatus(ToolSource.STATUS_PENDING);
                }
                updateQuietly(row);
            }
            if (row == null || ToolSource.ORIGIN_CONFIG.equals(row.getOrigin())) {
                try {
                    seedConnectionFromConfig(spec);
                } catch (org.springframework.dao.DataAccessException e) {
                    // 数据库不可用不阻断启动：来源行已尽量写入，连接与凭证等就绪后重试
                    log.warn("写入配置来源 {} 的连接配置失败（数据库不可用？）：{}",
                            entry.getKey(), e.getClass().getSimpleName());
                }
            }
        }

        for (ToolSource row : existing) {
            if (ToolSource.ORIGIN_CONFIG.equals(row.getOrigin())
                    && !configured.containsKey(row.getSourceKey())
                    && !ToolSource.STATUS_RETIRED.equals(row.getStatus())) {
                retireRow(row);
            }
        }
    }

    @Override
    public List<ToolSource> listAll() {
        return sourceMapper.selectList(new QueryWrapper<ToolSource>().orderByAsc("source_key"));
    }

    @Override
    public List<ToolSource> listActive() {
        return sourceMapper.selectList(new QueryWrapper<ToolSource>()
                .eq("enabled", 1)
                .ne("status", ToolSource.STATUS_RETIRED)
                .orderByAsc("source_key"));
    }

    @Override
    public Optional<ToolSource> find(String sourceKey) {
        return Optional.ofNullable(sourceMapper.selectById(sourceKey));
    }

    @Override
    @Transactional
    public ToolSource create(SourceCommand command) {
        validateCommand(command);
        if (sourceMapper.selectById(command.sourceKey()) != null) {
            throw new SourceConflictException("来源已存在：" + command.sourceKey());
        }
        if (command.identityMode() == null || command.identityMode().isBlank()) {
            throw new IllegalArgumentException("新建来源必须显式选择用户身份模式");
        }
        String identityMode = normalizeIdentityMode(command.identityMode());
        String headerName = normalizeHeaderName(command.onBehalfHeaderName());
        String fetchMode = normalizeFetchMode(command.contractFetchMode());
        boolean perUserToken = SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(identityMode);
        if (perUserToken && SourceConnectionService.FETCH_REUSE.equals(fetchMode)) {
            throw new IllegalArgumentException("每用户令牌模式的契约拉取认证只能是 none 或 dedicated");
        }
        PreparedCredential invoke;
        if (perUserToken) {
            if (command.invokeCredential() != null) {
                throw new IllegalArgumentException("每用户令牌模式使用用户个人令牌，不配置来源连接凭证");
            }
            invoke = null;
        } else {
            invoke = prepareCredential(command.invokeCredential(), "连接凭证", null);
        }
        PreparedCredential fetch = SourceConnectionService.FETCH_DEDICATED.equals(fetchMode)
                ? prepareCredential(command.contractFetchCredential(), "契约拉取凭证", null)
                : null;
        PreparedCredential oauth = prepareOAuthForCreate(command.oauthClient(), perUserToken);

        SourceConnection connection = new SourceConnection();
        connection.setSourceKey(command.sourceKey());
        connection.setIdentityMode(identityMode);
        connection.setOnBehalfHeaderName(headerName);
        connection.setContractFetchMode(fetchMode);
        applyUserTokenConfig(connection, command, perUserToken);

        ToolSource source = newSource(command.sourceKey(), command.contractUrl(), command.baseUrl(),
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
            savePreparedCredential(source.getSourceKey(), SourceConnectionService.PURPOSE_INVOKE, invoke);
        }
        if (fetch != null) {
            savePreparedCredential(source.getSourceKey(), SourceConnectionService.PURPOSE_CONTRACT_FETCH, fetch);
        }
        if (oauth != null) {
            savePreparedCredential(source.getSourceKey(), SourceConnectionService.PURPOSE_OAUTH_CLIENT, oauth);
        }
        log.info("管理端新增来源 {} -> {}", source.getSourceKey(), source.getContractUrl());
        return source;
    }

    @Override
    @Transactional
    public Optional<ToolSource> update(String sourceKey, SourceCommand command) {
        ToolSource source = sourceMapper.selectById(sourceKey);
        if (source == null) {
            return Optional.empty();
        }
        if (command == null || command.contractUrl() == null || command.contractUrl().isBlank()) {
            throw new IllegalArgumentException("contractUrl 不能为空");
        }
        validateUrl(command.contractUrl());
        source.setContractUrl(command.contractUrl().trim());
        source.setBaseUrl(command.baseUrl() == null ? source.getBaseUrl() : blankToNull(command.baseUrl()));
        source.setOrigin(ToolSource.ORIGIN_ADMIN);
        if (command.enabled() != null && !command.enabled()) {
            // 停用与下线同义：只置 enabled=0 只能阻止后续对账，已下发的工具仍会留在模型清单里
            retireRow(source);
        } else {
            if (command.enabled() != null) {
                source.setEnabled(1);
                if (ToolSource.STATUS_RETIRED.equals(source.getStatus())) {
                    source.setStatus(ToolSource.STATUS_PENDING);
                }
            }
            updateQuietly(source);
        }

        SourceConnection connection = connectionService.findConnection(sourceKey)
                .orElseGet(() -> SourceConnection.defaultFor(sourceKey));
        String previousIdentityMode = connection.getIdentityMode();
        String identityMode = command.identityMode() == null
                ? (connection.getIdentityMode() == null
                ? SourceConnectionService.IDENTITY_DELEGATION_HEADER : connection.getIdentityMode())
                : normalizeIdentityMode(command.identityMode());
        boolean perUserToken = SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(identityMode);
        if (perUserToken && command.invokeCredential() != null) {
            throw new IllegalArgumentException("每用户令牌模式使用用户个人令牌，不配置来源连接凭证");
        }
        if (!perUserToken && SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(previousIdentityMode)
                && command.invokeCredential() == null) {
            throw new IllegalArgumentException("从每用户令牌模式切回时必须重新配置连接凭证");
        }
        connection.setIdentityMode(identityMode);
        if (command.onBehalfHeaderName() != null) {
            connection.setOnBehalfHeaderName(normalizeHeaderName(command.onBehalfHeaderName()));
        }
        String fetchMode = command.contractFetchMode() == null
                ? connection.getContractFetchMode()
                : normalizeFetchMode(command.contractFetchMode());
        if (perUserToken && SourceConnectionService.FETCH_REUSE.equals(fetchMode)) {
            throw new IllegalArgumentException("每用户令牌模式的契约拉取认证只能是 none 或 dedicated");
        }
        connection.setContractFetchMode(fetchMode);
        applyUserTokenConfig(connection, command, perUserToken);

        PreparedCredential oauthToSave = null;
        boolean deleteOAuth = false;
        if (!perUserToken) {
            if (command.oauthClient() != null && !isBlankOAuth(command.oauthClient())) {
                throw new IllegalArgumentException("只有每用户令牌模式可配置 OAuth 授权登录");
            }
            deleteOAuth = true;
        } else if (command.oauthClient() != null) {
            if (isBlankOAuth(command.oauthClient())) {
                deleteOAuth = true;
            } else {
                oauthToSave = prepareOAuthClient(
                        command.oauthClient(), summaryOrNull(sourceKey, SourceConnectionService.PURPOSE_OAUTH_CLIENT));
            }
        }
        connectionService.saveConnection(connection);

        if (perUserToken) {
            // 每用户令牌替代来源连接凭证，切到该模式时清掉旧的来源连接凭证
            connectionService.deleteCredential(sourceKey, SourceConnectionService.PURPOSE_INVOKE);
        } else {
            SourceConnectionService.CredentialSummary invokePrev =
                    summaryOrNull(sourceKey, SourceConnectionService.PURPOSE_INVOKE);
            if (command.invokeCredential() != null) {
                PreparedCredential invoke = prepareCredential(
                        command.invokeCredential(), "连接凭证", invokePrev);
                savePreparedCredential(sourceKey, SourceConnectionService.PURPOSE_INVOKE, invoke);
            }
        }
        if (deleteOAuth) {
            connectionService.deleteCredential(sourceKey, SourceConnectionService.PURPOSE_OAUTH_CLIENT);
        } else if (oauthToSave != null) {
            savePreparedCredential(sourceKey, SourceConnectionService.PURPOSE_OAUTH_CLIENT, oauthToSave);
        }

        SourceConnectionService.CredentialSummary fetchPrev =
                summaryOrNull(sourceKey, SourceConnectionService.PURPOSE_CONTRACT_FETCH);
        if (SourceConnectionService.FETCH_DEDICATED.equals(fetchMode)) {
            boolean fetchCredentialProvided = command.contractFetchCredential() != null;
            if (fetchPrev == null && !fetchCredentialProvided) {
                throw new IllegalArgumentException("契约拉取认证为 dedicated 时必须配置契约拉取凭证");
            }
            if (fetchCredentialProvided) {
                PreparedCredential fetch = prepareCredential(
                        command.contractFetchCredential(), "契约拉取凭证", fetchPrev);
                savePreparedCredential(sourceKey, SourceConnectionService.PURPOSE_CONTRACT_FETCH, fetch);
            }
        } else if (command.contractFetchCredential() != null) {
            throw new IllegalArgumentException("只有契约拉取认证为 dedicated 时才可配置独立拉取凭证");
        } else {
            connectionService.deleteCredential(sourceKey, SourceConnectionService.PURPOSE_CONTRACT_FETCH);
        }

        log.info("管理端更新来源 {} -> {}", sourceKey, source.getContractUrl());
        return Optional.of(source);
    }

    @Override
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
        retireRow(source);
        return true;
    }

    private void seedConnectionFromConfig(GatewayProperties.Source spec) {
        SourceConnection connection = SourceConnection.defaultFor(spec.getId());
        connection.setIdentityMode(normalizeIdentityMode(spec.getIdentityMode()));
        if (SourceConnectionService.IDENTITY_PER_USER_TOKEN.equals(connection.getIdentityMode())) {
            throw new IllegalStateException("配置来源 " + spec.getId()
                    + "：每用户令牌模式请在管理后台登记（需配置令牌校验地址与用户名路径）");
        }
        connection.setOnBehalfHeaderName(normalizeHeaderName(spec.getOnBehalfHeaderName()));
        connection.setContractFetchMode(normalizeFetchMode(spec.getContractFetchMode()));
        connectionService.saveConnection(connection);

        Map<String, String> invokePublic = new LinkedHashMap<>();
        Map<String, String> invokeSecret = new LinkedHashMap<>();
        prepareStaticCredentialConfig(spec.getAuthType(), spec.getServiceKeyName(), spec.getServiceKeyValue(),
                invokePublic, invokeSecret, "配置来源 " + spec.getId() + " 的连接凭证");
        connectionService.saveCredential(spec.getId(), SourceConnectionService.PURPOSE_INVOKE,
                invokePublic.isEmpty() ? NoneAuthStrategy.TYPE : StaticHeaderAuthStrategy.TYPE,
                invokePublic, invokeSecret);

        if (SourceConnectionService.FETCH_DEDICATED.equals(connection.getContractFetchMode())) {
            Map<String, String> fetchPublic = new LinkedHashMap<>();
            Map<String, String> fetchSecret = new LinkedHashMap<>();
            prepareStaticCredentialConfig(spec.getContractFetchAuthType(),
                    spec.getContractFetchServiceKeyName(), spec.getContractFetchServiceKeyValue(),
                    fetchPublic, fetchSecret, "配置来源 " + spec.getId() + " 的契约拉取凭证");
            connectionService.saveCredential(spec.getId(), SourceConnectionService.PURPOSE_CONTRACT_FETCH,
                    fetchPublic.isEmpty() ? NoneAuthStrategy.TYPE : StaticHeaderAuthStrategy.TYPE,
                    fetchPublic, fetchSecret);
        } else {
            connectionService.deleteCredential(spec.getId(), SourceConnectionService.PURPOSE_CONTRACT_FETCH);
        }
    }

    private static void prepareStaticCredentialConfig(String authType, String keyName, String keyValue,
                                                      Map<String, String> publicConfig,
                                                      Map<String, String> secretConfig, String label) {
        String strategy = AuthStrategy.normalizeType(authType);
        if (NoneAuthStrategy.TYPE.equals(strategy) || keyName == null || keyName.isBlank()) {
            return;
        }
        if (!StaticHeaderAuthStrategy.TYPE.equals(strategy)) {
            throw new IllegalStateException(label + "：配置源当前只支持 static-header 或 none");
        }
        if (keyValue == null || keyValue.isBlank()) {
            throw new IllegalStateException(label + "：service-key-value 不能为空");
        }
        publicConfig.put(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, keyName.trim());
        secretConfig.put(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, keyValue);
    }

    private SourceConnectionService.CredentialSummary summaryOrNull(String sourceKey, String purpose) {
        try {
            return connectionService.credentialSummary(sourceKey, purpose).orElse(null);
        } catch (RuntimeException e) {
            // 凭证配置损坏时仍允许管理员通过更新重新录入覆盖
            log.warn("读取来源 {} 的 {} 凭证摘要失败：{}", sourceKey, purpose, e.getClass().getSimpleName());
            return null;
        }
    }

    private void retireRow(ToolSource source) {
        source.setEnabled(0);
        source.setStatus(ToolSource.STATUS_RETIRED);
        updateQuietly(source);
        int offlined = registryService.retireSource(
                source.getGatewayId() == null ? agentProperties.getGatewayId() : source.getGatewayId(),
                source.getSourceKey());
        log.info("来源 {} 已下线，软下线工具 {} 个", source.getSourceKey(), offlined);
        events.publishEvent(new ToolCatalogChangedEvent(source.getSourceKey()));
        // 来源禁用/下线时让该来源的动态令牌缓存立即失效（版本 0 表示来源级失效）
        events.publishEvent(new SourceCredentialChangedEvent(source.getSourceKey(), "*", 0L));
    }

    private Map<String, GatewayProperties.Source> validateConfigured() {
        Map<String, GatewayProperties.Source> byKey = new LinkedHashMap<>();
        List<GatewayProperties.Source> sources = gatewayProperties.getSources();
        for (int i = 0; i < sources.size(); i++) {
            GatewayProperties.Source source = sources.get(i);
            String path = "platform.gateway.sources[" + i + "]";
            if (source.getUrl() == null || source.getUrl().isBlank()) {
                throw new IllegalStateException(path + ".url 不能为空");
            }
            try {
                validateKey(source.getId(), path + ".id");
                validateUrl(source.getUrl());
            } catch (IllegalArgumentException e) {
                // 配置错误属于启动前置条件不满足，用 IllegalStateException 与请求参数错误区分
                throw new IllegalStateException(e.getMessage(), e);
            }
            if (byKey.putIfAbsent(source.getId(), source) != null) {
                throw new IllegalStateException(path + ".id 重复：" + source.getId());
            }
        }
        return byKey;
    }

    private static void validateCommand(SourceCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        validateKey(command.sourceKey(), "sourceKey");
        if (command.contractUrl() == null || command.contractUrl().isBlank()) {
            throw new IllegalArgumentException("contractUrl 不能为空");
        }
        validateUrl(command.contractUrl());
    }

    private static PreparedCredential prepareCredential(CredentialCommand command, String label,
                                                        SourceConnectionService.CredentialSummary previous) {
        if (command == null) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        String strategy = normalizeStrategy(command.strategyType(), label);
        if (NoneAuthStrategy.TYPE.equals(strategy)) {
            return new PreparedCredential(strategy, Map.of(), Map.of());
        }
        Map<String, String> publicInput = command.publicConfig() == null ? Map.of() : command.publicConfig();
        Map<String, String> secretInput = command.secretConfig();
        // 只有同一策略下已保存过敏感值时才允许编辑时留空保持；切换策略必须重新提供敏感值
        boolean canKeepSecret = previous != null && previous.secretConfigured()
                && strategy.equals(previous.strategyType());
        if (StaticHeaderAuthStrategy.TYPE.equals(strategy)) {
            String headerName = blankToNull(publicInput.get(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME));
            if (headerName == null) {
                throw new IllegalArgumentException(label + "的 headerName 不能为空");
            }
            Map<String, String> publicNorm = Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, headerName);
            if (secretInput == null) {
                if (!canKeepSecret) {
                    throw new IllegalArgumentException(label + "的 headerValue 不能为空");
                }
                return new PreparedCredential(strategy, publicNorm, null);
            }
            String headerValue = secretInput.get(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE);
            if (headerValue == null || headerValue.isBlank()) {
                throw new IllegalArgumentException(label + "的 headerValue 不能为空");
            }
            return new PreparedCredential(strategy, publicNorm,
                    Map.of(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, headerValue));
        }
        Map<String, String> publicNorm = normalizeFormLoginPublic(publicInput, label);
        if (secretInput == null) {
            if (!canKeepSecret) {
                throw new IllegalArgumentException(label + "的 password 不能为空");
            }
            return new PreparedCredential(strategy, publicNorm, null);
        }
        String password = secretInput.get(FormLoginTokenAuthStrategy.CONFIG_PASSWORD);
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException(label + "的 password 不能为空");
        }
        return new PreparedCredential(strategy, publicNorm,
                Map.of(FormLoginTokenAuthStrategy.CONFIG_PASSWORD, password));
    }

    /** 校验并补齐表单登录配置默认值；公开配置只含非敏感项，密码走 secretConfig。 */
    private static Map<String, String> normalizeFormLoginPublic(Map<String, String> input, String label) {
        String loginUrl = blankToNull(input.get(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL));
        if (loginUrl == null) {
            throw new IllegalArgumentException(label + "的 loginUrl 不能为空");
        }
        validateHttpUrl(loginUrl, label + "的 loginUrl");
        String contentType = FormLoginTokenAuthStrategy.normalizeContentType(
                input.get(FormLoginTokenAuthStrategy.CONFIG_CONTENT_TYPE));
        if (contentType == null) {
            throw new IllegalArgumentException(label
                    + "的 contentType 只支持 application/json 或 application/x-www-form-urlencoded");
        }
        String usernameField = defaultIfBlank(input.get(FormLoginTokenAuthStrategy.CONFIG_USERNAME_FIELD),
                FormLoginTokenAuthStrategy.DEFAULT_USERNAME_FIELD);
        String passwordField = defaultIfBlank(input.get(FormLoginTokenAuthStrategy.CONFIG_PASSWORD_FIELD),
                FormLoginTokenAuthStrategy.DEFAULT_PASSWORD_FIELD);
        String username = blankToNull(input.get(FormLoginTokenAuthStrategy.CONFIG_USERNAME));
        if (username == null) {
            throw new IllegalArgumentException(label + "的 username 不能为空");
        }
        String tokenJsonPath = blankToNull(input.get(FormLoginTokenAuthStrategy.CONFIG_TOKEN_JSON_PATH));
        if (tokenJsonPath == null) {
            throw new IllegalArgumentException(label + "的 tokenJsonPath 不能为空");
        }
        long ttlSeconds = parseLongInput(input.get(FormLoginTokenAuthStrategy.CONFIG_TOKEN_TTL_SECONDS),
                FormLoginTokenAuthStrategy.DEFAULT_TOKEN_TTL_SECONDS);
        if (ttlSeconds <= 0 || ttlSeconds > FormLoginTokenAuthStrategy.MAX_TOKEN_TTL_SECONDS) {
            throw new IllegalArgumentException(label + "的 tokenTtlSeconds 超出范围（1–"
                    + FormLoginTokenAuthStrategy.MAX_TOKEN_TTL_SECONDS + "）");
        }
        long refreshAhead = parseLongInput(input.get(FormLoginTokenAuthStrategy.CONFIG_REFRESH_AHEAD_SECONDS),
                FormLoginTokenAuthStrategy.DEFAULT_REFRESH_AHEAD_SECONDS);
        if (refreshAhead < 0 || refreshAhead >= ttlSeconds) {
            throw new IllegalArgumentException(label
                    + "的 refreshAheadSeconds 必须不小于 0 且小于 tokenTtlSeconds");
        }
        String tokenPrefix = input.containsKey(FormLoginTokenAuthStrategy.CONFIG_TOKEN_PREFIX)
                && input.get(FormLoginTokenAuthStrategy.CONFIG_TOKEN_PREFIX) != null
                ? input.get(FormLoginTokenAuthStrategy.CONFIG_TOKEN_PREFIX)
                : FormLoginTokenAuthStrategy.DEFAULT_TOKEN_PREFIX;
        String refreshUrl = blankToNull(input.get(FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL));
        String refreshTokenField = defaultIfBlank(
                input.get(FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_FIELD),
                FormLoginTokenAuthStrategy.DEFAULT_REFRESH_TOKEN_FIELD);
        String refreshTokenJsonPath = blankToNull(
                input.get(FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_JSON_PATH));
        if (refreshUrl != null) {
            validateHttpUrl(refreshUrl, label + "的 refreshUrl");
            if (refreshTokenJsonPath == null) {
                throw new IllegalArgumentException(label + "配置 refreshUrl 时必须提供 refreshTokenJsonPath");
            }
        }

        Map<String, String> normalized = new LinkedHashMap<>();
        normalized.put(FormLoginTokenAuthStrategy.CONFIG_LOGIN_URL, loginUrl);
        normalized.put(FormLoginTokenAuthStrategy.CONFIG_CONTENT_TYPE, contentType);
        normalized.put(FormLoginTokenAuthStrategy.CONFIG_USERNAME_FIELD, usernameField);
        normalized.put(FormLoginTokenAuthStrategy.CONFIG_PASSWORD_FIELD, passwordField);
        normalized.put(FormLoginTokenAuthStrategy.CONFIG_USERNAME, username);
        normalized.put(FormLoginTokenAuthStrategy.CONFIG_TOKEN_JSON_PATH, tokenJsonPath);
        normalized.put(FormLoginTokenAuthStrategy.CONFIG_TOKEN_TTL_SECONDS, Long.toString(ttlSeconds));
        normalized.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_AHEAD_SECONDS, Long.toString(refreshAhead));
        normalized.put(FormLoginTokenAuthStrategy.CONFIG_TOKEN_PREFIX, tokenPrefix);
        if (refreshUrl != null) {
            normalized.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_URL, refreshUrl);
            normalized.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_FIELD, refreshTokenField);
            normalized.put(FormLoginTokenAuthStrategy.CONFIG_REFRESH_TOKEN_JSON_PATH, refreshTokenJsonPath);
        }
        return normalized;
    }

    private static long parseLongInput(String raw, long fallback) {
        String value = blankToNull(raw);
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
        String trimmed = blankToNull(value);
        return trimmed == null ? fallback : trimmed;
    }

    private static void validateHttpUrl(String url, String label) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(label + "不合法：" + url);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException(label + "必须是 http(s) URL：" + url);
        }
    }

    private void savePreparedCredential(String sourceKey, String purpose, PreparedCredential credential) {
        connectionService.saveCredential(sourceKey, purpose, credential.strategyType(),
                credential.publicConfig(), credential.secretConfig());
    }

    private static String normalizeStrategy(String strategyType, String label) {
        if (strategyType == null || strategyType.isBlank()) {
            throw new IllegalArgumentException(label + "的策略类型不能为空");
        }
        String strategy = strategyType.trim().toLowerCase();
        if (!SUPPORTED_STRATEGIES.contains(strategy)) {
            throw new IllegalArgumentException(label + "不支持的策略类型：" + strategyType
                    + "（当前支持 none / static-header / form-login-token）");
        }
        return strategy;
    }

    private static String normalizeIdentityMode(String identityMode) {
        String mode = identityMode == null || identityMode.isBlank()
                ? SourceConnectionService.IDENTITY_DELEGATION_HEADER
                : identityMode.trim().toLowerCase();
        if (!SUPPORTED_IDENTITY_MODES.contains(mode)) {
            throw new IllegalArgumentException("不支持的用户身份模式：" + identityMode);
        }
        return mode;
    }

    /** 每用户令牌模式的注入头名、前缀与绑定校验配置；非该模式不校验也不覆盖已有值。 */
    private static void applyUserTokenConfig(SourceConnection connection, SourceCommand command,
                                             boolean perUserToken) {
        if (!perUserToken) {
            return;
        }
        String headerName = command.userTokenHeaderName() != null
                ? normalizeUserTokenHeaderName(command.userTokenHeaderName())
                : normalizeUserTokenHeaderName(connection.getUserTokenHeaderName());
        String prefix = command.userTokenPrefix() != null
                ? normalizeUserTokenPrefix(command.userTokenPrefix())
                : normalizeUserTokenPrefix(connection.getUserTokenPrefix());
        String verifyUrl = command.userTokenVerifyUrl() != null
                ? blankToNull(command.userTokenVerifyUrl())
                : blankToNull(connection.getUserTokenVerifyUrl());
        if (verifyUrl == null) {
            throw new IllegalArgumentException("每用户令牌模式必须配置令牌校验地址 userTokenVerifyUrl");
        }
        validateHttpUrl(verifyUrl, "每用户令牌校验地址");
        String usernamePath = command.userTokenUsernameJsonPath() != null
                ? blankToNull(command.userTokenUsernameJsonPath())
                : blankToNull(connection.getUserTokenUsernameJsonPath());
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

    private static String normalizeUserTokenHeaderName(String headerName) {
        String value = headerName == null || headerName.isBlank()
                ? SourceConnectionService.DEFAULT_USER_TOKEN_HEADER : headerName.trim();
        if (!value.matches("[A-Za-z0-9-]{1,64}")) {
            throw new IllegalArgumentException("个人令牌请求头名只允许字母、数字和连字符，最长 64");
        }
        return value;
    }

    private static String normalizeUserTokenPrefix(String prefix) {
        if (prefix == null) {
            return SourceConnectionService.DEFAULT_USER_TOKEN_PREFIX;
        }
        if (prefix.length() > 64) {
            throw new IllegalArgumentException("个人令牌前缀最长 64 字符");
        }
        return prefix;
    }

    private static PreparedCredential prepareOAuthForCreate(OAuthClientCommand command,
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

    private static boolean isBlankOAuth(OAuthClientCommand command) {
        return command == null
                || (isBlank(command.authorizeUrl()) && isBlank(command.tokenUrl())
                && isBlank(command.clientId()) && isBlank(command.clientSecret())
                && isBlank(command.scope()));
    }

    private static PreparedCredential prepareOAuthClient(OAuthClientCommand command,
                                                         SourceConnectionService.CredentialSummary previous) {
        String authorizeUrl = blankToNull(command.authorizeUrl());
        if (authorizeUrl == null) {
            throw new IllegalArgumentException("OAuth 授权地址 authorizeUrl 不能为空");
        }
        validateHttpUrl(authorizeUrl, "OAuth 授权地址 authorizeUrl");
        String tokenUrl = blankToNull(command.tokenUrl());
        if (tokenUrl == null) {
            throw new IllegalArgumentException("OAuth 令牌地址 tokenUrl 不能为空");
        }
        validateHttpUrl(tokenUrl, "OAuth 令牌地址 tokenUrl");
        String clientId = blankToNull(command.clientId());
        if (clientId == null) {
            throw new IllegalArgumentException("OAuth Client ID 不能为空");
        }
        String scope = blankToNull(command.scope());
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

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String normalizeFetchMode(String fetchMode) {
        String mode = fetchMode == null || fetchMode.isBlank()
                ? SourceConnectionService.FETCH_NONE
                : fetchMode.trim().toLowerCase();
        if (!SUPPORTED_FETCH_MODES.contains(mode)) {
            throw new IllegalArgumentException("不支持的契约拉取认证方式：" + fetchMode);
        }
        return mode;
    }

    private static String normalizeHeaderName(String headerName) {
        String value = headerName == null || headerName.isBlank()
                ? SourceConnectionService.DEFAULT_ON_BEHALF_HEADER
                : headerName.trim();
        if (!value.matches("[A-Za-z0-9-]{1,64}")) {
            throw new IllegalArgumentException("代表用户头名只允许字母、数字和连字符，最长 64");
        }
        return value;
    }

    private static void validateKey(String key, String field) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空（来源标识必须稳定且唯一）");
        }
        if (!key.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new IllegalArgumentException(field + " 只允许字母、数字、点、下划线和连字符，最长 128");
        }
    }

    private static void validateUrl(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("契约地址不合法：" + url);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("契约地址必须是 http(s) URL：" + url);
        }
    }

    private ToolSource newSource(String key, String contractUrl, String baseUrl, String origin) {
        ToolSource source = new ToolSource();
        source.setSourceKey(key);
        source.setGatewayId(agentProperties.getGatewayId());
        source.setContractUrl(contractUrl);
        source.setBaseUrl(blankToNull(baseUrl));
        source.setOrigin(origin);
        source.setEnabled(1);
        source.setStatus(ToolSource.STATUS_PENDING);
        source.setToolCount(0);
        source.setLastAdded(0);
        source.setLastUpdated(0);
        source.setLastStale(0);
        source.setLastBreaking(0);
        return source;
    }

    private void updateQuietly(ToolSource source) {
        try {
            sourceMapper.updateById(source);
        } catch (Exception e) {
            log.warn("写入来源 {} 失败：{}", source.getSourceKey(), e.toString());
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private record PreparedCredential(String strategyType, Map<String, String> publicConfig,
                                      Map<String, String> secretConfig) {
    }
}
