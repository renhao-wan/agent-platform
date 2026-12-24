package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import io.github.renhaowan.platform.agent.auth.IdentityProviderRegistry;
import io.github.renhaowan.platform.agent.auth.UserIdentityService;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.UserIdentity;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserIdentityMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.QueryKeywords;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class UserIdentityServiceImpl implements UserIdentityService {

    private static final Pattern PROVIDER_PATTERN = Pattern.compile("[a-z0-9_-]{1,32}");

    private final UserIdentityMapper identityMapper;
    private final AppUserMapper userMapper;
    private final IdentityProviderRegistry providerRegistry;

    @Override
    public List<ProviderView> providers() {
        return providerRegistry.all().stream()
                .map(provider -> new ProviderView(provider.provider(), provider.displayName(),
                        provider.supportsManualBinding(),
                        provider.supportsManualBinding() ? null : provider.manualBindingDisabledReason(),
                        provider.externalIdHint(),
                        provider.autoProvisionedIdentity(), provider.supportsDisplayNameLookup()))
                .toList();
    }

    @Override
    public void provisionForNewPlatformUser(Long userId, String username) {
        if (userId == null || username == null || username.isBlank()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        for (IdentityProvider provider : providerRegistry.all()) {
            for (String externalUserId : provider.identitiesForNewPlatformUser(username)) {
                if (externalUserId == null || externalUserId.isBlank()) {
                    continue;
                }
                UserIdentity row = new UserIdentity();
                row.setProvider(provider.provider());
                row.setExternalUserId(externalUserId.strip());
                row.setUserId(userId);
                row.setBoundVia(UserIdentity.BOUND_VIA_AUTO);
                row.setCreatedAt(now);
                row.setUpdatedAt(now);
                identityMapper.insert(row);
            }
        }
    }

    @Override
    public Optional<Long> findUserId(String provider, String externalUserId) {
        if (provider == null || provider.isBlank() || externalUserId == null || externalUserId.isBlank()) {
            return Optional.empty();
        }
        UserIdentity row = identityMapper.selectOne(new QueryWrapper<UserIdentity>()
                .eq("provider", provider).eq("external_user_id", externalUserId));
        return row == null ? Optional.empty() : Optional.of(row.getUserId());
    }

    @Override
    public PageResult<IdentityView> page(PageQuery page, String provider, String keyword) {
        QueryWrapper<UserIdentity> query = new QueryWrapper<>();
        if (provider != null && !provider.isBlank()) {
            query.eq("provider", provider.strip());
        }
        String k = QueryKeywords.normalized(keyword);
        if (!k.isEmpty()) {
            String like = QueryKeywords.likePattern(k.toLowerCase());
            Long uid = QueryKeywords.parseId(k);
            query.and(w -> {
                w.apply("LOWER(provider) LIKE {0}", like)
                        .or().apply("LOWER(external_user_id) LIKE {0}", like)
                        .or().apply("user_id IN (SELECT id FROM app_user WHERE LOWER(username) LIKE {0})", like);
                if (uid != null) {
                    w.or().eq("user_id", uid);
                }
            });
        }
        long total = QueryKeywords.countOf(identityMapper.selectCount(query));
        if (total == 0) {
            return PageResult.of(List.of(), 0, page);
        }
        query.orderByAsc("provider", "external_user_id").last(page.limitClause());
        List<UserIdentity> rows = identityMapper.selectList(query);
        List<Long> userIds = rows.stream().map(UserIdentity::getUserId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> usernames = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (AppUser user : userMapper.selectBatchIds(userIds)) {
                usernames.put(user.getId(), user.getUsername());
            }
        }
        List<IdentityView> items = rows.stream()
                .map(row -> view(row, usernames.get(row.getUserId())))
                .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public IdentityView bind(String provider, String externalUserId, Long userId) {
        IdentityProvider resolved = requireManualProvider(provider);
        String prov = resolved.provider();
        String external = requireExternal(externalUserId);
        if (userId == null) {
            throw new IllegalArgumentException("用户 id 不能为空");
        }
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new IllegalArgumentException("平台用户不存在：" + userId);
        }
        String resolvedName = resolved.resolveDisplayName(external).orElse(null);
        UserIdentity existing = identityMapper.selectOne(new QueryWrapper<UserIdentity>()
                .eq("provider", prov).eq("external_user_id", external));
        LocalDateTime now = LocalDateTime.now();
        if (existing != null) {
            existing.setUserId(userId);
            existing.setBoundVia(UserIdentity.BOUND_VIA_MANUAL);
            if (resolvedName != null) {
                existing.setDisplayName(resolvedName);
            }
            existing.setUpdatedAt(now);
            identityMapper.updateById(existing);
            return view(existing, user.getUsername());
        }
        UserIdentity row = new UserIdentity();
        row.setProvider(prov);
        row.setExternalUserId(external);
        row.setUserId(userId);
        row.setDisplayName(resolvedName);
        row.setBoundVia(UserIdentity.BOUND_VIA_MANUAL);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        identityMapper.insert(row);
        return view(row, user.getUsername());
    }

    @Override
    public IdentityView refreshProfile(String provider, String externalUserId) {
        String prov = requireProvider(provider);
        String external = requireExternal(externalUserId);
        IdentityProvider found = providerRegistry.find(prov)
                .orElseThrow(() -> new IllegalArgumentException("不支持的身份提供方：" + prov));
        if (!found.supportsDisplayNameLookup()) {
            throw new IllegalArgumentException("该身份提供方不支持刷新资料");
        }
        UserIdentity existing = identityMapper.selectOne(new QueryWrapper<UserIdentity>()
                .eq("provider", prov).eq("external_user_id", external));
        if (existing == null) {
            throw new IllegalArgumentException("绑定不存在：" + prov + "/" + external);
        }
        String resolved = found.resolveDisplayName(external)
                .orElseThrow(() -> new IllegalArgumentException("未获取到可读名称，可能未开通通讯录权限或用户不存在"));
        existing.setDisplayName(resolved);
        existing.setUpdatedAt(LocalDateTime.now());
        identityMapper.updateById(existing);
        AppUser user = existing.getUserId() == null ? null : userMapper.selectById(existing.getUserId());
        return view(existing, user == null ? null : user.getUsername());
    }

    @Override
    public boolean unbind(String provider, String externalUserId) {
        String prov = requireManualProvider(provider).provider();
        if (externalUserId == null || externalUserId.isBlank()) {
            return false;
        }
        return identityMapper.delete(new QueryWrapper<UserIdentity>()
                .eq("provider", prov).eq("external_user_id", externalUserId)) > 0;
    }

    private IdentityProvider requireManualProvider(String provider) {
        String value = requireProvider(provider);
        IdentityProvider found = providerRegistry.find(value)
                .orElseThrow(() -> new IllegalArgumentException("不支持的身份提供方：" + value));
        if (!found.supportsManualBinding()) {
            throw new IllegalArgumentException(found.manualBindingDisabledReason());
        }
        return found;
    }

    private static String requireProvider(String provider) {
        String value = provider == null ? "" : provider.strip();
        if (!PROVIDER_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("provider 只允许小写字母、数字、下划线和连字符，最长 32");
        }
        return value;
    }

    private static String requireExternal(String externalUserId) {
        String value = externalUserId == null ? "" : externalUserId.strip();
        if (value.isEmpty() || value.length() > 128) {
            throw new IllegalArgumentException("外部用户标识不能为空且不超过 128 字符");
        }
        return value;
    }

    private static IdentityView view(UserIdentity row, String username) {
        return new IdentityView(row.getId(), row.getProvider(), row.getExternalUserId(),
                row.getUserId(), username, row.getDisplayName(), row.getBoundVia(), row.getUpdatedAt());
    }
}
