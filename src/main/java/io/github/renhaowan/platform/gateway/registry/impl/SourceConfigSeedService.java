package io.github.renhaowan.platform.gateway.registry.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.gateway.GatewayProperties;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.NoneAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.StaticHeaderAuthStrategy;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/** 配置文件来源种子：新增、刷新 CONFIG 来源、移除后软下线；数据库不可用时不让启动失败。 */
@Slf4j
@Service
public class SourceConfigSeedService {

    private final GatewayProperties gatewayProperties;
    private final ToolSourceMapper sourceMapper;
    private final SourceConnectionService connectionService;
    private final SourceLifecycleService lifecycle;

    public SourceConfigSeedService(GatewayProperties gatewayProperties,
                                   ToolSourceMapper sourceMapper,
                                   SourceConnectionService connectionService,
                                   SourceLifecycleService lifecycle) {
        this.gatewayProperties = gatewayProperties;
        this.sourceMapper = sourceMapper;
        this.connectionService = connectionService;
        this.lifecycle = lifecycle;
    }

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
                    sourceMapper.insert(lifecycle.newSource(spec.getId(), spec.getUrl(), spec.getBaseUrl(),
                            ToolSource.ORIGIN_CONFIG));
                } catch (Exception e) {
                    log.warn("写入配置来源 {} 失败：{}", entry.getKey(), e.toString());
                }
            } else if (ToolSource.ORIGIN_CONFIG.equals(row.getOrigin())) {
                row.setContractUrl(spec.getUrl());
                row.setBaseUrl(SourceConfigSupport.blankToNull(spec.getBaseUrl()));
                row.setEnabled(1);
                if (ToolSource.STATUS_RETIRED.equals(row.getStatus())) {
                    row.setStatus(ToolSource.STATUS_PENDING);
                }
                lifecycle.updateQuietly(row);
            }
            if (row == null || ToolSource.ORIGIN_CONFIG.equals(row.getOrigin())) {
                try {
                    seedConnectionFromConfig(spec);
                } catch (DataAccessException e) {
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
                lifecycle.retireRow(row);
            }
        }
    }

    private void seedConnectionFromConfig(GatewayProperties.Source spec) {
        SourceConnection connection = SourceConnection.defaultFor(spec.getId());
        connection.setIdentityMode(SourceConfigSupport.normalizeIdentityMode(spec.getIdentityMode()));
        if (SourceConfigSupport.isPerUserTokenMode(connection.getIdentityMode())) {
            throw new IllegalStateException("配置来源 " + spec.getId()
                    + "：每用户令牌模式请在管理后台登记（需配置令牌校验地址与用户名路径）");
        }
        connection.setOnBehalfHeaderName(SourceConfigSupport.normalizeHeaderName(spec.getOnBehalfHeaderName()));
        connection.setContractFetchMode(SourceConfigSupport.normalizeFetchMode(spec.getContractFetchMode()));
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
                SourceConfigSupport.validateKey(source.getId(), path + ".id");
                SourceConfigSupport.validateUrl(source.getUrl());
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
}
