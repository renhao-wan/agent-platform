package io.github.renhaowan.platform.gateway.usertoken.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import io.github.renhaowan.platform.common.credential.CredentialAad;
import io.github.renhaowan.platform.common.credential.CredentialEncryption;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserToken;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenBindCode;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenBindCodeMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 个人令牌与绑定码的持久化边界：加密保存、一次性绑定码消费与统一失效更新。 */
@Component
public class UserTokenStore {

    private final UserTokenMapper tokenMapper;
    private final UserTokenBindCodeMapper bindCodeMapper;
    private final CredentialEncryption encryption;
    private final Clock clock;

    @Autowired
    public UserTokenStore(UserTokenMapper tokenMapper,
                          UserTokenBindCodeMapper bindCodeMapper,
                          CredentialEncryption encryption) {
        this(tokenMapper, bindCodeMapper, encryption, Clock.systemDefaultZone());
    }

    UserTokenStore(UserTokenMapper tokenMapper,
                   UserTokenBindCodeMapper bindCodeMapper,
                   CredentialEncryption encryption,
                   Clock clock) {
        this.tokenMapper = tokenMapper;
        this.bindCodeMapper = bindCodeMapper;
        this.encryption = encryption;
        this.clock = clock;
    }

    LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    UserToken findToken(String sourceKey, Long userId) {
        return tokenMapper.selectOne(new QueryWrapper<UserToken>()
                .eq("source_key", sourceKey).eq("user_id", userId));
    }

    UserTokenBindCode requireUsableBindCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("绑定链接无效，请在飞书重新发送 /bind 获取新的链接");
        }
        UserTokenBindCode row = bindCodeMapper.selectOne(new QueryWrapper<UserTokenBindCode>()
                .eq("code_hash", UserTokenSupport.sha256(code.trim())));
        LocalDateTime now = now();
        if (row == null || row.getUsedAt() != null || row.getExpiresAt() == null
                || !row.getExpiresAt().isAfter(now)) {
            throw new IllegalArgumentException("绑定链接无效或已过期，请在飞书重新发送 /bind 获取新的链接");
        }
        return row;
    }

    /** 替换某用户在某来源下的未使用绑定码；重新发送后旧链接立即作废。 */
    @Transactional
    public void replaceBindCode(String sourceKey, Long userId, String code, LocalDateTime now, long ttlSeconds) {
        bindCodeMapper.delete(new QueryWrapper<UserTokenBindCode>()
                .eq("source_key", sourceKey).eq("user_id", userId).isNull("used_at"));
        UserTokenBindCode row = new UserTokenBindCode();
        row.setCodeHash(UserTokenSupport.sha256(code));
        row.setSourceKey(sourceKey);
        row.setUserId(userId);
        row.setCreatedAt(now);
        row.setExpiresAt(now.plusSeconds(ttlSeconds));
        bindCodeMapper.insert(row);
    }

    /**
     * 绑定成功的原子提交：消费一次性绑定码并保存加密令牌。
     * 外部令牌校验与 OAuth 换取必须在事务外完成，避免持有数据库事务等待网络。
     */
    @Transactional
    public void commitBoundToken(long bindCodeId, String sourceKey, Long userId,
                                 String accessToken, String refreshToken,
                                 String backendUsername, LocalDateTime now) {
        int consumed = bindCodeMapper.update(null, new UpdateWrapper<UserTokenBindCode>()
                .eq("id", bindCodeId)
                .isNull("used_at")
                .gt("expires_at", now)
                .set("used_at", now));
        if (consumed == 0) {
            throw new IllegalArgumentException("绑定链接已使用或已过期，请在飞书重新发送 /bind 获取新的链接");
        }
        saveBoundToken(sourceKey, userId, accessToken, refreshToken, backendUsername, now);
    }

    String decryptAccessToken(UserToken row) {
        return encryption.decrypt(row.getTokenCiphertext(),
                CredentialAad.userToken(row.getSourceKey(), row.getUserId()));
    }

    /**
     * 统一失效更新：按需校验当前密文未被替换，并按需清空密文。
     * 管理员撤销与业务系统 401 都走这一条路径，避免两处更新条件漂移。
     */
    boolean invalidate(UserToken row, String reason, boolean guardCiphertext,
                       boolean clearCiphertext, LocalDateTime now) {
        UpdateWrapper<UserToken> update = new UpdateWrapper<UserToken>()
                .eq("id", row.getId())
                .set("status", UserToken.STATUS_INVALID)
                .set("status_reason", UserTokenSupport.truncateReason(reason))
                .set("updated_at", now);
        if (clearCiphertext) {
            update.set("token_ciphertext", null).set("refresh_token_ciphertext", null);
        }
        if (guardCiphertext && row.getTokenCiphertext() != null) {
            update.eq("token_ciphertext", row.getTokenCiphertext());
        }
        return tokenMapper.update(null, update) > 0;
    }

    private void saveBoundToken(String sourceKey, Long userId, String accessToken, String refreshToken,
                                String backendUsername, LocalDateTime now) {
        String cipher = encryption.encrypt(accessToken, CredentialAad.userToken(sourceKey, userId));
        String refreshCipher = refreshToken == null || refreshToken.isBlank() ? null
                : encryption.encrypt(refreshToken, CredentialAad.userRefreshToken(sourceKey, userId));
        UserToken existing = findToken(sourceKey, userId);
        if (existing == null) {
            UserToken created = new UserToken();
            created.setSourceKey(sourceKey);
            created.setUserId(userId);
            created.setTokenCiphertext(cipher);
            created.setRefreshTokenCiphertext(refreshCipher);
            created.setBackendUsername(backendUsername);
            created.setStatus(UserToken.STATUS_ACTIVE);
            created.setStatusReason(null);
            created.setVerifiedAt(now);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            tokenMapper.insert(created);
        } else {
            existing.setTokenCiphertext(cipher);
            existing.setRefreshTokenCiphertext(refreshCipher);
            existing.setBackendUsername(backendUsername);
            existing.setStatus(UserToken.STATUS_ACTIVE);
            existing.setStatusReason(null);
            existing.setVerifiedAt(now);
            existing.setUpdatedAt(now);
            tokenMapper.updateById(existing);
        }
    }
}
