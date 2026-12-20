package io.github.renhaowan.platform.gateway.credential.impl;

import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.auth.AuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.NoneAuthStrategy;
import io.github.renhaowan.platform.gateway.forward.auth.StaticHeaderAuthStrategy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 存量来源凭证迁移：旧库 {@code tool_source} 的凭证列读取后加密写入 {@code source_credential}，
 * 再删除旧列。新库没有旧列直接跳过；失败时保留旧列，下次启动幂等重试。
 * 必须在配置种子（Order 0）之前执行。
 */
@Slf4j
@Component
@Order(-10)
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "platform.credential", name = "maintenance-enabled",
        havingValue = "true", matchIfMissing = true)
public class LegacyCredentialMigrator implements ApplicationRunner {

    private static final List<String> LEGACY_COLUMNS = List.of(
            "auth_type", "service_key_name", "service_key_value");

    private final JdbcTemplate jdbcTemplate;
    private final SourceConnectionService connectionService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            migrate();
        } catch (Exception e) {
            // 数据库不可用或迁移失败不阻断启动；旧列保留，下次启动重试
            log.warn("存量来源凭证迁移跳过：{}", e.getClass().getSimpleName());
        }
    }

    public void migrate() {
        if (legacyColumns().isEmpty()) {
            return;
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT source_key, auth_type, service_key_name, service_key_value FROM tool_source");
        int migrated = 0;
        for (Map<String, Object> row : rows) {
            String sourceKey = asString(row.get("source_key"));
            if (sourceKey == null || sourceKey.isBlank()) {
                continue;
            }
            if (migrateRow(sourceKey, asString(row.get("auth_type")),
                    asString(row.get("service_key_name")), asString(row.get("service_key_value")))) {
                migrated++;
            }
        }
        jdbcTemplate.execute("ALTER TABLE tool_source DROP COLUMN IF EXISTS auth_type, "
                + "DROP COLUMN IF EXISTS service_key_name, DROP COLUMN IF EXISTS service_key_value");
        log.info("存量来源凭证迁移完成：处理 {} 个来源，移除 tool_source 旧凭证列", migrated);
    }

    private boolean migrateRow(String sourceKey, String authType, String keyName, String keyValue) {
        if (connectionService.findConnection(sourceKey).isEmpty()) {
            connectionService.saveConnection(SourceConnection.defaultFor(sourceKey));
        }
        if (connectionService.credentialSummary(sourceKey, SourceConnectionService.PURPOSE_INVOKE).isPresent()) {
            return false;
        }
        String strategy = AuthStrategy.normalizeType(authType);
        boolean anonymous = NoneAuthStrategy.TYPE.equals(strategy)
                || ((keyName == null || keyName.isBlank()) && (keyValue == null || keyValue.isBlank()));
        if (anonymous) {
            connectionService.saveCredential(sourceKey, SourceConnectionService.PURPOSE_INVOKE,
                    NoneAuthStrategy.TYPE, Map.of(), Map.of());
            return true;
        }
        Map<String, String> publicConfig = new LinkedHashMap<>();
        Map<String, String> secretConfig = new LinkedHashMap<>();
        if (keyName != null && !keyName.isBlank()) {
            publicConfig.put(StaticHeaderAuthStrategy.CONFIG_HEADER_NAME, keyName.trim());
        }
        if (keyValue != null && !keyValue.isBlank()) {
            secretConfig.put(StaticHeaderAuthStrategy.CONFIG_HEADER_VALUE, keyValue);
        }
        connectionService.saveCredential(sourceKey, SourceConnectionService.PURPOSE_INVOKE,
                StaticHeaderAuthStrategy.TYPE, publicConfig, secretConfig);
        return true;
    }

    private Set<String> legacyColumns() {
        List<String> found = jdbcTemplate.queryForList(
                "SELECT column_name FROM information_schema.columns "
                        + "WHERE table_schema = current_schema() AND table_name = 'tool_source' "
                        + "AND column_name IN ('auth_type', 'service_key_name', 'service_key_value')",
                String.class);
        return new HashSet<>(found);
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }
}
