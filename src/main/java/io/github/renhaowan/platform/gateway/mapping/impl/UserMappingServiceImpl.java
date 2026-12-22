package io.github.renhaowan.platform.gateway.mapping.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.QueryKeywords;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import io.github.renhaowan.platform.gateway.mapping.UserMapping;
import io.github.renhaowan.platform.gateway.mapping.UserMappingMapper;
import io.github.renhaowan.platform.gateway.mapping.UserMappingService;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@RequiredArgsConstructor
@Service
public class UserMappingServiceImpl implements UserMappingService {

    private final UserMappingMapper mappingMapper;
    private final AppUserMapper userMapper;
    private final SourceConnectionService sourceConnectionService;

    @Override
    public Optional<String> findExternalUserId(String sourceKey, Long userId) {
        if (sourceKey == null || sourceKey.isBlank() || userId == null) {
            return Optional.empty();
        }
        UserMapping row = mappingMapper.selectOne(new QueryWrapper<UserMapping>()
                .eq("source_key", sourceKey).eq("user_id", userId));
        if (row == null || row.getExternalUserId() == null || row.getExternalUserId().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(row.getExternalUserId());
    }

    @Override
    public PageResult<MappingView> page(String sourceKey, PageQuery page, String keyword) {
        QueryWrapper<UserMapping> query = new QueryWrapper<>();
        if (sourceKey != null && !sourceKey.isBlank()) {
            query.eq("source_key", sourceKey.strip());
        }
        String k = QueryKeywords.normalized(keyword);
        if (!k.isEmpty()) {
            String like = QueryKeywords.likePattern(k.toLowerCase());
            Long uid = QueryKeywords.parseId(k);
            query.and(w -> {
                w.apply("LOWER(external_user_id) LIKE {0}", like);
                if (uid != null) {
                    w.or().eq("user_id", uid);
                }
            });
        }
        long total = QueryKeywords.countOf(mappingMapper.selectCount(query));
        if (total == 0) {
            return PageResult.of(List.of(), 0, page);
        }
        query.orderByAsc("source_key", "user_id").last(page.limitClause());
        List<MappingView> items = mappingMapper.selectList(query).stream()
                .map(UserMappingServiceImpl::view).toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public MappingView upsert(String sourceKey, Long userId, String externalUserId) {
        String source = requireSource(sourceKey);
        SourceConnection connection = sourceConnectionService.findConnection(source)
                .orElseThrow(() -> new IllegalArgumentException("业务系统来源不存在：" + source));
        if (!OutboundIdentityMode.from(connection.getIdentityMode())
                .map(OutboundIdentityMode::mappingEligible).orElse(false)) {
            throw new IllegalArgumentException("来源 " + source + " 未启用代表用户头身份模式，不需要配置业务系统用户映射");
        }
        String external = requireExternal(externalUserId);
        if (userId == null) {
            throw new IllegalArgumentException("用户 id 不能为空");
        }
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new IllegalArgumentException("平台用户不存在：" + userId);
        }
        UserMapping byExternal = mappingMapper.selectOne(new QueryWrapper<UserMapping>()
                .eq("source_key", source).eq("external_user_id", external));
        if (byExternal != null && !byExternal.getUserId().equals(userId)) {
            throw new IllegalArgumentException("该外部账号已被其他平台用户绑定：" + external);
        }
        UserMapping existing = mappingMapper.selectOne(new QueryWrapper<UserMapping>()
                .eq("source_key", source).eq("user_id", userId));
        LocalDateTime now = LocalDateTime.now();
        if (existing != null) {
            existing.setExternalUserId(external);
            existing.setUpdatedAt(now);
            mappingMapper.updateById(existing);
            return view(existing);
        }
        UserMapping row = new UserMapping();
        row.setSourceKey(source);
        row.setUserId(userId);
        row.setExternalUserId(external);
        row.setUpdatedAt(now);
        mappingMapper.insert(row);
        return view(row);
    }

    @Override
    public boolean delete(String sourceKey, Long userId) {
        if (sourceKey == null || sourceKey.isBlank() || userId == null) {
            return false;
        }
        return mappingMapper.delete(new QueryWrapper<UserMapping>()
                .eq("source_key", sourceKey).eq("user_id", userId)) > 0;
    }

    @Override
    public ImportResult importCsv(String csv) {
        if (csv == null || csv.isBlank()) {
            return new ImportResult(0, 0, List.of());
        }
        int imported = 0;
        int skipped = 0;
        List<String> errors = new ArrayList<>();
        String[] lines = csv.split("\\r?\\n");
        boolean firstContentLine = true;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty() || line.startsWith("#")) {
                skipped++;
                continue;
            }
            if (firstContentLine) {
                firstContentLine = false;
                if (line.toLowerCase().startsWith("source_key")) {
                    skipped++;
                    continue;
                }
            }
            String[] cols = line.split(",", -1);
            if (cols.length != 3 || cols[0].isBlank() || cols[1].isBlank() || cols[2].isBlank()) {
                errors.add("第 " + (i + 1) + " 行格式错误，应为 source_key,用户标识,external_user_id");
                continue;
            }
            try {
                Long userId = resolveUserId(cols[1].strip());
                upsert(cols[0].strip(), userId, cols[2].strip());
                imported++;
            } catch (IllegalArgumentException e) {
                errors.add("第 " + (i + 1) + " 行：" + e.getMessage());
            }
        }
        return new ImportResult(imported, skipped, errors);
    }

    private Long resolveUserId(String userRef) {
        try {
            return Long.parseLong(userRef);
        } catch (NumberFormatException ignored) {
            AppUser user = userMapper.selectOne(new QueryWrapper<AppUser>().eq("username", userRef));
            if (user == null) {
                throw new IllegalArgumentException("平台用户不存在：" + userRef);
            }
            return user.getId();
        }
    }

    private static String requireSource(String sourceKey) {
        String source = sourceKey == null ? "" : sourceKey.strip();
        if (source.isEmpty() || source.length() > 128) {
            throw new IllegalArgumentException("来源标识不能为空且不超过 128 字符");
        }
        return source;
    }

    private static String requireExternal(String externalUserId) {
        String external = externalUserId == null ? "" : externalUserId.strip();
        if (external.isEmpty() || external.length() > 128) {
            throw new IllegalArgumentException("业务系统用户号不能为空且不超过 128 字符");
        }
        return external;
    }

    private static MappingView view(UserMapping row) {
        return new MappingView(row.getId(), row.getSourceKey(), row.getUserId(),
                row.getExternalUserId(), row.getUpdatedAt());
    }
}
