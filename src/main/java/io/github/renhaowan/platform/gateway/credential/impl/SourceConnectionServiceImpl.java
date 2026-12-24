package io.github.renhaowan.platform.gateway.credential.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.common.credential.CredentialAad;
import io.github.renhaowan.platform.common.credential.CredentialEncryption;
import io.github.renhaowan.platform.gateway.credential.CredentialUnavailableException;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.SourceCredentialChangedEvent;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.credential.entity.SourceCredential;
import io.github.renhaowan.platform.gateway.credential.mapper.SourceConnectionMapper;
import io.github.renhaowan.platform.gateway.credential.mapper.SourceCredentialMapper;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/** SourceConnectionService 实现：连接配置与加密凭证的持久化。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SourceConnectionServiceImpl implements SourceConnectionService {

    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private final SourceConnectionMapper connectionMapper;
    private final SourceCredentialMapper credentialMapper;
    private final CredentialEncryption encryption;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher events;

    @Override
    public Optional<SourceConnection> findConnection(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(connectionMapper.selectById(sourceKey));
    }

    @Override
    public void saveConnection(SourceConnection connection) {
        SourceConnection existing = connectionMapper.selectById(connection.getSourceKey());
        if (connection.getOnBehalfHeaderName() == null || connection.getOnBehalfHeaderName().isBlank()) {
            connection.setOnBehalfHeaderName(DEFAULT_ON_BEHALF_HEADER);
        }
        if (connection.getContractFetchMode() == null || connection.getContractFetchMode().isBlank()) {
            connection.setContractFetchMode(FETCH_NONE);
        }
        if (connection.getUserTokenHeaderName() == null || connection.getUserTokenHeaderName().isBlank()) {
            connection.setUserTokenHeaderName(DEFAULT_USER_TOKEN_HEADER);
        }
        if (connection.getUserTokenPrefix() == null) {
            connection.setUserTokenPrefix(DEFAULT_USER_TOKEN_PREFIX);
        }
        connection.setUpdatedAt(LocalDateTime.now());
        if (existing == null) {
            connectionMapper.insert(connection);
        } else {
            connectionMapper.updateById(connection);
        }
    }

    @Override
    public void saveCredential(String sourceKey, String purpose, String strategyType,
                               Map<String, String> publicConfig, Map<String, String> secretConfig) {
        SourceCredential existing = findRow(sourceKey, purpose);
        String publicJson = writeMap(publicConfig == null ? Map.of() : publicConfig);
        String secretCiphertext;
        if (secretConfig == null) {
            secretCiphertext = existing == null ? null : existing.getSecretCiphertext();
        } else if (secretConfig.isEmpty()) {
            secretCiphertext = null;
        } else {
            secretCiphertext = encryption.encrypt(writeMap(secretConfig), aad(sourceKey, purpose));
        }

        long version = existing == null || existing.getCredentialVersion() == null
                ? 1L : existing.getCredentialVersion() + 1;
        SourceCredential row = existing == null ? new SourceCredential() : existing;
        if (row.getId() == null) {
            row.setSourceKey(sourceKey);
            row.setPurpose(purpose);
        }
        row.setStrategyType(strategyType);
        row.setPublicConfig(publicJson);
        row.setSecretCiphertext(secretCiphertext);
        row.setCredentialVersion(version);
        row.setUpdatedAt(LocalDateTime.now());
        if (row.getId() == null) {
            credentialMapper.insert(row);
        } else {
            credentialMapper.updateById(row);
        }
        events.publishEvent(new SourceCredentialChangedEvent(sourceKey, purpose, version));
    }

    @Override
    public void deleteCredential(String sourceKey, String purpose) {
        SourceCredential existing = findRow(sourceKey, purpose);
        if (existing != null) {
            credentialMapper.deleteById(existing.getId());
            events.publishEvent(new SourceCredentialChangedEvent(sourceKey, purpose, 0));
        }
    }

    @Override
    public void purgeForSource(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) {
            return;
        }
        credentialMapper.delete(new QueryWrapper<SourceCredential>().eq("source_key", sourceKey));
        connectionMapper.deleteById(sourceKey);
        events.publishEvent(new SourceCredentialChangedEvent(sourceKey, "*", 0));
    }

    @Override
    public Optional<CredentialSummary> credentialSummary(String sourceKey, String purpose) {
        SourceCredential row = findRow(sourceKey, purpose);
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(new CredentialSummary(row.getStrategyType(),
                readPublicConfig(row.getPublicConfig()),
                row.getSecretCiphertext() != null && !row.getSecretCiphertext().isBlank()));
    }

    @Override
    public Optional<ResolvedCredential> resolveCredential(String sourceKey, String purpose) {
        SourceCredential row = findRow(sourceKey, purpose);
        if (row == null) {
            return Optional.empty();
        }
        Map<String, String> publicConfig = readPublicConfig(row.getPublicConfig());
        Map<String, String> secretConfig = decryptSecret(row, sourceKey, purpose);
        return Optional.of(new ResolvedCredential(row.getStrategyType(), publicConfig, secretConfig));
    }

    @Override
    public CredentialInspection inspectCredential(String sourceKey, String purpose) {
        SourceCredential row = findRow(sourceKey, purpose);
        if (row == null) {
            return CredentialInspection.missing();
        }
        try {
            Map<String, String> publicConfig = readPublicConfig(row.getPublicConfig());
            if (row.getSecretCiphertext() != null && !row.getSecretCiphertext().isBlank()) {
                decryptSecret(row, sourceKey, purpose);
            }
            boolean secretConfigured = row.getSecretCiphertext() != null
                    && !row.getSecretCiphertext().isBlank();
            return CredentialInspection.ok(new CredentialSummary(
                    row.getStrategyType(), publicConfig, secretConfigured));
        } catch (CredentialUnavailableException e) {
            log.warn("来源 {} 的 {} 凭证配置不可读：{}", sourceKey, purpose, e.getMessage());
            return CredentialInspection.corrupted();
        }
    }

    /** 解密失败或密文内容无法解析时抛 CredentialUnavailableException，不泄露密文与原文。 */
    private Map<String, String> decryptSecret(SourceCredential row, String sourceKey, String purpose) {
        Map<String, String> secretConfig = new LinkedHashMap<>();
        if (row.getSecretCiphertext() == null || row.getSecretCiphertext().isBlank()) {
            return secretConfig;
        }
        try {
            String json = encryption.decrypt(row.getSecretCiphertext(), aad(sourceKey, purpose));
            Map<String, String> parsed = objectMapper.readValue(json, MAP_TYPE);
            if (parsed != null) {
                secretConfig.putAll(parsed);
            }
        } catch (Exception e) {
            // 不把密文、密钥或原始异常带进上层/日志
            log.warn("来源 {} 的 {} 凭证无法解密或解析：{}", sourceKey, purpose,
                    e.getClass().getSimpleName());
            throw new CredentialUnavailableException("凭证无法解密");
        }
        return secretConfig;
    }

    private SourceCredential findRow(String sourceKey, String purpose) {
        return credentialMapper.selectOne(new QueryWrapper<SourceCredential>()
                .eq("source_key", sourceKey)
                .eq("purpose", purpose));
    }

    private String writeMap(Map<String, String> values) {
        try {
            return objectMapper.writeValueAsString(values);
        } catch (Exception e) {
            throw new IllegalArgumentException("凭证配置无法序列化");
        }
    }

    private Map<String, String> readPublicConfig(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, String> parsed = objectMapper.readValue(json, MAP_TYPE);
            if (parsed == null || parsed.isEmpty()) {
                return Map.of();
            }
            return Collections.unmodifiableMap(new LinkedHashMap<>(parsed));
        } catch (Exception e) {
            throw new CredentialUnavailableException("凭证配置损坏");
        }
    }

    private static String aad(String sourceKey, String purpose) {
        return CredentialAad.sourceCredential(sourceKey, purpose);
    }
}
