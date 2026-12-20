package io.github.renhaowan.platform.common.credential;

import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 密钥轮换的批量重加密：把来源凭证与模型 API Key 中非当前密钥加密的记录（旧密钥密文 / 历史明文）
 * 改写为当前密钥密文。幂等、可重跑；更新时带旧值条件，避免覆盖并发写入的新凭证。
 * 启动时执行一次（Order -5，在存量迁移之后、配置种子之前）；旧密钥剩余记录数降为 0 后
 * 即可从环境变量移除 {@code CREDENTIAL_ENCRYPTION_KEY_PREVIOUS}。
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
        int credentials = reencryptSourceCredentials();
        int modelKeys = reencryptModelKeys();
        int userTokens = reencryptUserTokens();
        int failures = lastSourceFailures + lastModelFailures + lastUserTokenFailures;
        int remaining = countSourceRemaining() + countModelRemaining() + countUserTokenRemaining();
        log.info("凭证密钥轮换检查完成：重加密来源凭证 {} 条、模型 API Key {} 条、用户令牌 {} 条，失败 {} 条，非当前密钥剩余 {} 条",
                credentials, modelKeys, userTokens, failures, remaining);
        return new Report(credentials, modelKeys, userTokens, failures, remaining);
    }

    private int lastSourceFailures;
    private int lastModelFailures;
    private int lastUserTokenFailures;

    private int reencryptSourceCredentials() {
        lastSourceFailures = 0;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, source_key, purpose, secret_ciphertext FROM source_credential "
                        + "WHERE secret_ciphertext IS NOT NULL AND secret_ciphertext <> ''");
        int reencrypted = 0;
        for (Map<String, Object> row : rows) {
            String ciphertext = (String) row.get("secret_ciphertext");
            if (encryption.isEncryptedWithCurrentKey(ciphertext)) {
                continue;
            }
            long id = ((Number) row.get("id")).longValue();
            String sourceKey = (String) row.get("source_key");
            String purpose = (String) row.get("purpose");
            try {
                String aad = CredentialAad.sourceCredential(sourceKey, purpose);
                String plain = encryption.isEncrypted(ciphertext)
                        ? encryption.decrypt(ciphertext, aad)
                        : ciphertext;
                String rewritten = encryption.encrypt(plain, aad);
                int updated = jdbcTemplate.update(
                        "UPDATE source_credential SET secret_ciphertext = ? "
                                + "WHERE id = ? AND secret_ciphertext = ?",
                        rewritten, id, ciphertext);
                if (updated > 0) {
                    reencrypted++;
                }
            } catch (Exception e) {
                lastSourceFailures++;
                log.warn("来源 {} 的 {} 凭证（id={}）重加密失败，已跳过：{}",
                        sourceKey, purpose, id, e.getClass().getSimpleName());
            }
        }
        return reencrypted;
    }

    private int reencryptModelKeys() {
        lastModelFailures = 0;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT capability, api_key FROM ai_model_config "
                        + "WHERE api_key IS NOT NULL AND api_key <> ''");
        int reencrypted = 0;
        for (Map<String, Object> row : rows) {
            String capability = (String) row.get("capability");
            String stored = (String) row.get("api_key");
            if (encryption.isEncryptedWithCurrentKey(stored)) {
                continue;
            }
            try {
                String aad = CredentialAad.aiModel(capability);
                String plain = encryption.isEncrypted(stored)
                        ? encryption.decrypt(stored, aad)
                        : stored;
                String rewritten = encryption.encrypt(plain, aad);
                int updated = jdbcTemplate.update(
                        "UPDATE ai_model_config SET api_key = ? WHERE capability = ? AND api_key = ?",
                        rewritten, capability, stored);
                if (updated > 0) {
                    reencrypted++;
                }
            } catch (Exception e) {
                lastModelFailures++;
                log.warn("模型能力 {} 的 API Key 重加密失败，已跳过：{}", capability, e.getClass().getSimpleName());
            }
        }
        return reencrypted;
    }

    private int countSourceRemaining() {
        List<String> values = jdbcTemplate.queryForList(
                "SELECT secret_ciphertext FROM source_credential "
                        + "WHERE secret_ciphertext IS NOT NULL AND secret_ciphertext <> ''", String.class);
        int count = 0;
        for (String value : values) {
            if (!encryption.isEncryptedWithCurrentKey(value)) {
                count++;
            }
        }
        return count;
    }

    private int countModelRemaining() {
        List<String> values = jdbcTemplate.queryForList(
                "SELECT api_key FROM ai_model_config WHERE api_key IS NOT NULL AND api_key <> ''",
                String.class);
        int count = 0;
        for (String value : values) {
            if (!encryption.isEncryptedWithCurrentKey(value)) {
                count++;
            }
        }
        return count;
    }

    private int reencryptUserTokens() {
        lastUserTokenFailures = 0;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, user_id, source_key, token_ciphertext, refresh_token_ciphertext FROM user_token");
        int reencrypted = 0;
        for (Map<String, Object> row : rows) {
            long id = ((Number) row.get("id")).longValue();
            String sourceKey = (String) row.get("source_key");
            Object userIdRaw = row.get("user_id");
            Long userId = userIdRaw == null ? null : ((Number) userIdRaw).longValue();
            String token = (String) row.get("token_ciphertext");
            int updatedToken = reencryptUserTokenColumn(id, sourceKey, userId, token,
                    CredentialAad.userToken(sourceKey, userId),
                    "UPDATE user_token SET token_ciphertext = ? WHERE id = ? AND token_ciphertext = ?",
                    "access");
            if (updatedToken < 0) {
                lastUserTokenFailures++;
            } else {
                reencrypted += updatedToken;
            }
            String refresh = (String) row.get("refresh_token_ciphertext");
            int updatedRefresh = reencryptUserTokenColumn(id, sourceKey, userId, refresh,
                    CredentialAad.userRefreshToken(sourceKey, userId),
                    "UPDATE user_token SET refresh_token_ciphertext = ? WHERE id = ? AND refresh_token_ciphertext = ?",
                    "refresh");
            if (updatedRefresh < 0) {
                lastUserTokenFailures++;
            } else {
                reencrypted += updatedRefresh;
            }
        }
        return reencrypted;
    }

    /** 返回 1 表示重加密一条，0 表示无需处理或跳过，-1 表示失败。 */
    private int reencryptUserTokenColumn(long id, String sourceKey, Long userId, String ciphertext,
                                         String aad, String updateSql, String field) {
        if (ciphertext == null || ciphertext.isEmpty()
                || encryption.isEncryptedWithCurrentKey(ciphertext)) {
            return 0;
        }
        try {
            String plain = encryption.isEncrypted(ciphertext)
                    ? encryption.decrypt(ciphertext, aad)
                    : ciphertext;
            String rewritten = encryption.encrypt(plain, aad);
            return jdbcTemplate.update(updateSql, rewritten, id, ciphertext) > 0 ? 1 : 0;
        } catch (Exception e) {
            log.warn("用户令牌（source={} user={} id={} field={}）重加密失败，已跳过：{}",
                    sourceKey, userId, id, field, e.getClass().getSimpleName());
            return -1;
        }
    }

    private int countUserTokenRemaining() {
        List<String> tokenValues = jdbcTemplate.queryForList(
                "SELECT token_ciphertext FROM user_token "
                        + "WHERE token_ciphertext IS NOT NULL AND token_ciphertext <> ''", String.class);
        List<String> refreshValues = jdbcTemplate.queryForList(
                "SELECT refresh_token_ciphertext FROM user_token "
                        + "WHERE refresh_token_ciphertext IS NOT NULL AND refresh_token_ciphertext <> ''",
                String.class);
        int count = 0;
        for (String value : tokenValues) {
            if (!encryption.isEncryptedWithCurrentKey(value)) {
                count++;
            }
        }
        for (String value : refreshValues) {
            if (!encryption.isEncryptedWithCurrentKey(value)) {
                count++;
            }
        }
        return count;
    }

    public record Report(int reencryptedSourceCredentials, int reencryptedModelKeys,
                         int reencryptedUserTokens, int failures, int remainingNonCurrent) {
    }
}
