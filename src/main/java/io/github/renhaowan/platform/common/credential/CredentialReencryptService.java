package io.github.renhaowan.platform.common.credential;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 密钥轮换的批量重加密：把来源凭证、模型 API Key 与用户令牌中非当前密钥加密的记录
 * （旧密钥密文 / 历史明文）改写为当前密钥密文。幂等、可重跑；更新时带旧值条件，
 * 避免覆盖并发写入的新凭证。启动时执行一次（Order -5，在存量迁移之后、配置种子之前）。
 */
@Slf4j
@Component
@Order(-5)
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "platform.credential", name = "maintenance-enabled",
        havingValue = "true", matchIfMissing = true)
public class CredentialReencryptService implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;
    private final CredentialEncryption encryption;

    @Override
    public void run(ApplicationArguments args) {
        try {
            reencryptAll();
        } catch (Exception e) {
            log.warn("凭证密钥轮换重加密跳过：{}", e.getClass().getSimpleName());
        }
    }

    public Report reencryptAll() {
        TableResult source = reencryptTable(sourceCredentialTable());
        TableResult model = reencryptTable(modelKeyTable());
        TableResult userToken = reencryptTable(userTokenTable());
        int failures = source.failures() + model.failures() + userToken.failures();
        int remaining = source.remaining() + model.remaining() + userToken.remaining();
        log.info("凭证密钥轮换检查完成：重加密来源凭证 {} 条、模型 API Key {} 条、用户令牌 {} 条，失败 {} 条，非当前密钥剩余 {} 条",
                source.reencrypted(), model.reencrypted(), userToken.reencrypted(), failures, remaining);
        return new Report(source.reencrypted(), model.reencrypted(), userToken.reencrypted(),
                failures, remaining);
    }

    private TableResult reencryptTable(ReencryptTable table) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(table.selectSql());
        int reencrypted = 0;
        int failures = 0;
        for (Map<String, Object> row : rows) {
            for (ColumnRule rule : table.columns()) {
                String ciphertext = stringValue(row, rule.column());
                if (ciphertext == null || ciphertext.isEmpty()
                        || encryption.isEncryptedWithCurrentKey(ciphertext)) {
                    continue;
                }
                try {
                    String aad = rule.aadResolver().apply(row);
                    String plain = encryption.isEncrypted(ciphertext)
                            ? encryption.decrypt(ciphertext, aad)
                            : ciphertext;
                    String rewritten = encryption.encrypt(plain, aad);
                    int updated = jdbcTemplate.update(rule.updateSql(), rewritten,
                            rule.keyResolver().apply(row), ciphertext);
                    if (updated > 0) {
                        reencrypted++;
                    }
                } catch (Exception e) {
                    failures++;
                    log.warn("{}（字段 {}）重加密失败，已跳过：{}", table.rowLabel().apply(row),
                            rule.column(), e.getClass().getSimpleName());
                }
            }
        }
        return new TableResult(reencrypted, failures, countRemaining(table));
    }

    private int countRemaining(ReencryptTable table) {
        int count = 0;
        for (ColumnRule rule : table.columns()) {
            List<String> values = jdbcTemplate.queryForList(rule.remainingSql(), String.class);
            for (String value : values) {
                if (!encryption.isEncryptedWithCurrentKey(value)) {
                    count++;
                }
            }
        }
        return count;
    }

    private static ReencryptTable sourceCredentialTable() {
        return new ReencryptTable(
                "SELECT id, source_key, purpose, secret_ciphertext FROM source_credential "
                        + "WHERE secret_ciphertext IS NOT NULL AND secret_ciphertext <> ''",
                List.of(new ColumnRule(
                        "secret_ciphertext",
                        "SELECT secret_ciphertext FROM source_credential "
                                + "WHERE secret_ciphertext IS NOT NULL AND secret_ciphertext <> ''",
                        "UPDATE source_credential SET secret_ciphertext = ? "
                                + "WHERE id = ? AND secret_ciphertext = ?",
                        row -> CredentialAad.sourceCredential(
                                stringValue(row, "source_key"), stringValue(row, "purpose")),
                        row -> numberValue(row, "id"))),
                row -> "来源 " + row.get("source_key") + " 的 " + row.get("purpose")
                        + " 凭证（id=" + row.get("id") + "）");
    }

    private static ReencryptTable modelKeyTable() {
        return new ReencryptTable(
                "SELECT id, name, api_key FROM ai_model_config "
                        + "WHERE api_key IS NOT NULL AND api_key <> ''",
                List.of(new ColumnRule(
                        "api_key",
                        "SELECT api_key FROM ai_model_config WHERE api_key IS NOT NULL AND api_key <> ''",
                        "UPDATE ai_model_config SET api_key = ? WHERE id = ? AND api_key = ?",
                        row -> CredentialAad.aiModel(String.valueOf(row.get("id"))),
                        row -> numberValue(row, "id"))),
                row -> "模型配置 " + row.get("name") + "（id=" + row.get("id") + "）");
    }

    private static ReencryptTable userTokenTable() {
        return new ReencryptTable(
                "SELECT id, user_id, source_key, token_ciphertext, refresh_token_ciphertext FROM user_token",
                List.of(
                        new ColumnRule(
                                "token_ciphertext",
                                "SELECT token_ciphertext FROM user_token "
                                        + "WHERE token_ciphertext IS NOT NULL AND token_ciphertext <> ''",
                                "UPDATE user_token SET token_ciphertext = ? "
                                        + "WHERE id = ? AND token_ciphertext = ?",
                                row -> CredentialAad.userToken(
                                        stringValue(row, "source_key"), nullableLong(row, "user_id")),
                                row -> numberValue(row, "id")),
                        new ColumnRule(
                                "refresh_token_ciphertext",
                                "SELECT refresh_token_ciphertext FROM user_token "
                                        + "WHERE refresh_token_ciphertext IS NOT NULL "
                                        + "AND refresh_token_ciphertext <> ''",
                                "UPDATE user_token SET refresh_token_ciphertext = ? "
                                        + "WHERE id = ? AND refresh_token_ciphertext = ?",
                                row -> CredentialAad.userRefreshToken(
                                        stringValue(row, "source_key"), nullableLong(row, "user_id")),
                                row -> numberValue(row, "id"))),
                row -> "用户令牌（source=" + row.get("source_key") + " user=" + row.get("user_id")
                        + " id=" + row.get("id") + "）");
    }

    private static String stringValue(Map<String, Object> row, String column) {
        Object value = row.get(column);
        return value == null ? null : value.toString();
    }

    private static Long nullableLong(Map<String, Object> row, String column) {
        Object value = row.get(column);
        return value == null ? null : ((Number) value).longValue();
    }

    private static Long numberValue(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }

    private record ColumnRule(String column, String remainingSql, String updateSql,
                              Function<Map<String, Object>, String> aadResolver,
                              Function<Map<String, Object>, Object> keyResolver) {
    }

    private record ReencryptTable(String selectSql, List<ColumnRule> columns,
                                  Function<Map<String, Object>, String> rowLabel) {
    }

    private record TableResult(int reencrypted, int failures, int remaining) {
    }

    public record Report(int reencryptedSourceCredentials, int reencryptedModelKeys,
                         int reencryptedUserTokens, int failures, int remainingNonCurrent) {
    }
}
