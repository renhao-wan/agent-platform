package io.github.renhaowan.platform.gateway.usertoken.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.QueryKeywords;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserToken;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 令牌查询与状态用例：调用前解析、401 标记失效、管理员分页与撤销。 */
@Slf4j
@Service
public class UserTokenStateService {

    private final UserTokenStore store;
    private final UserTokenMapper tokenMapper;
    private final AppUserMapper appUserMapper;

    public UserTokenStateService(UserTokenStore store, UserTokenMapper tokenMapper,
                                 AppUserMapper appUserMapper) {
        this.store = store;
        this.tokenMapper = tokenMapper;
        this.appUserMapper = appUserMapper;
    }

    public UserTokenService.Resolution resolveForInvocation(String sourceKey, Long userId) {
        if (sourceKey == null || sourceKey.isBlank() || userId == null) {
            return UserTokenService.Resolution.missing();
        }
        UserToken row = store.findToken(sourceKey, userId);
        if (row == null) {
            return UserTokenService.Resolution.missing();
        }
        if (!UserToken.STATUS_ACTIVE.equals(row.getStatus())) {
            return UserTokenService.Resolution.invalid(row.getStatusReason());
        }
        String cipher = row.getTokenCiphertext();
        if (cipher == null || cipher.isBlank()) {
            return UserTokenService.Resolution.invalid("令牌为空");
        }
        try {
            String token = store.decryptAccessToken(row);
            if (token == null || token.isBlank()) {
                return UserTokenService.Resolution.invalid("令牌为空");
            }
            return UserTokenService.Resolution.active(token, row.getBackendUsername());
        } catch (Exception e) {
            log.warn("来源 {} 用户 {} 的个人令牌无法解密：{}", sourceKey, userId,
                    e.getClass().getSimpleName());
            return UserTokenService.Resolution.invalid("令牌无法解密");
        }
    }

    public UserTokenService.TokenStatus tokenStatus(String sourceKey, Long userId) {
        return switch (resolveForInvocation(sourceKey, userId).status()) {
            case ACTIVE -> UserTokenService.TokenStatus.ACTIVE;
            case MISSING -> UserTokenService.TokenStatus.MISSING;
            case INVALID -> UserTokenService.TokenStatus.INVALID;
        };
    }

    public void markInvalid(String sourceKey, Long userId, String failedToken, String reason) {
        if (sourceKey == null || sourceKey.isBlank() || userId == null) {
            return;
        }
        UserToken row = store.findToken(sourceKey, userId);
        if (row == null || !UserToken.STATUS_ACTIVE.equals(row.getStatus())) {
            return;
        }
        if (failedToken != null && row.getTokenCiphertext() != null) {
            try {
                String current = store.decryptAccessToken(row);
                if (!failedToken.equals(current)) {
                    return;
                }
            } catch (Exception e) {
                log.warn("来源 {} 用户 {} 的令牌解密失败，无法比对失败令牌：{}",
                        sourceKey, userId, e.getClass().getSimpleName());
                store.invalidate(row, "令牌无法解密", false, false, store.now());
                return;
            }
        }
        boolean updated = store.invalidate(row, reason, true, true, store.now());
        if (updated) {
            log.warn("来源 {} 用户 {} 的个人令牌已标记失效：{}", sourceKey, userId, reason);
        }
    }

    public PageResult<UserTokenService.BindingView> page(String sourceKey, Long userId,
                                                          PageQuery page, String keyword, String status) {
        QueryWrapper<UserToken> query = new QueryWrapper<>();
        if (sourceKey != null && !sourceKey.isBlank()) {
            query.eq("source_key", sourceKey.trim());
        }
        if (userId != null) {
            query.eq("user_id", userId);
        }
        if (status != null && !status.isBlank()) {
            String normalizedStatus = status.strip();
            if (!UserToken.STATUS_ACTIVE.equals(normalizedStatus)
                    && !UserToken.STATUS_INVALID.equals(normalizedStatus)) {
                throw new IllegalArgumentException("status 只能是 ACTIVE 或 INVALID");
            }
            query.eq("status", normalizedStatus);
        }
        String k = QueryKeywords.normalized(keyword);
        if (!k.isEmpty()) {
            String like = QueryKeywords.likePattern(k.toLowerCase());
            Long uid = QueryKeywords.parseId(k);
            query.and(w -> {
                w.apply("LOWER(source_key) LIKE {0}", like)
                        .or().apply("LOWER(backend_username) LIKE {0}", like)
                        .or().apply("user_id IN (SELECT id FROM app_user WHERE LOWER(username) LIKE {0})", like);
                if (uid != null) {
                    w.or().eq("user_id", uid);
                }
            });
        }
        long total = QueryKeywords.countOf(tokenMapper.selectCount(query));
        if (total == 0) {
            return PageResult.of(List.of(), 0, page);
        }
        query.orderByAsc("source_key", "user_id").last(page.limitClause());
        List<UserToken> rows = tokenMapper.selectList(query);
        Map<Long, String> usernames = new LinkedHashMap<>();
        List<Long> userIds = rows.stream().map(UserToken::getUserId).distinct().toList();
        if (!userIds.isEmpty()) {
            List<AppUser> users = appUserMapper.selectBatchIds(userIds);
            if (users != null) {
                usernames = users.stream().collect(Collectors.toMap(
                        AppUser::getId, AppUser::getUsername, (a, b) -> a));
            }
        }
        Map<Long, String> finalUsernames = usernames;
        List<UserTokenService.BindingView> items = rows.stream()
                .map(row -> new UserTokenService.BindingView(row.getId(), row.getSourceKey(),
                        row.getUserId(), finalUsernames.get(row.getUserId()), row.getBackendUsername(),
                        row.getStatus(), row.getStatusReason(), row.getVerifiedAt(), row.getCreatedAt(),
                        row.getUpdatedAt()))
                .toList();
        return PageResult.of(items, total, page);
    }

    public boolean revoke(String sourceKey, Long userId) {
        if (sourceKey == null || sourceKey.isBlank() || userId == null) {
            return false;
        }
        UserToken row = store.findToken(sourceKey, userId);
        if (row == null) {
            return false;
        }
        store.invalidate(row, "管理员已撤销", false, true, store.now());
        log.info("管理员撤销了来源 {} 用户 {} 的个人令牌", sourceKey, userId);
        return true;
    }
}
