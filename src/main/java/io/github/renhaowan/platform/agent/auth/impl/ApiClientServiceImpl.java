package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.CallerAuthStrategy;
import io.github.renhaowan.platform.agent.auth.CallerDisabledException;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.entity.ApiClient;
import io.github.renhaowan.platform.agent.auth.mapper.ApiClientMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.QueryKeywords;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ApiClientServiceImpl implements ApiClientService {

    private static final Pattern CLIENT_ID_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private final ApiClientMapper clientMapper;
    private final CallerAuthStrategyRegistry strategyRegistry;
    private final RbacAuditService auditService;

    @Override
    public Optional<ApiClient> findEnabled(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return Optional.empty();
        }
        ApiClient client = clientMapper.selectById(clientId);
        if (client == null || client.getEnabled() == null || client.getEnabled() != ApiClient.STATUS_ENABLED) {
            return Optional.empty();
        }
        return Optional.of(client);
    }

    @Override
    public void requireEnabled(String clientId) {
        if (findEnabled(clientId).isEmpty()) {
            throw new CallerDisabledException(clientId);
        }
    }

    @Override
    public boolean authenticate(String clientId, String clientSecret) {
        if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
            return false;
        }
        ApiClient client = clientMapper.selectById(clientId);
        if (client == null) {
            return false;
        }
        if (client.getEnabled() == null || client.getEnabled() != ApiClient.STATUS_ENABLED) {
            throw new CallerDisabledException(clientId);
        }
        CallerAuthStrategy strategy = strategyRegistry.find(client.getAuthType()).orElse(null);
        if (strategy == null || !strategy.secretCredential()) {
            return false;
        }
        return strategy.verifyCredential(client.getSecretHash(), clientSecret);
    }

    @Override
    public CreatedClient create(String clientId, String name) {
        String id = clientId == null ? "" : clientId.strip();
        if (!CLIENT_ID_PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException("clientId 只允许字母、数字、点、下划线和连字符，最长 64");
        }
        if (name == null || name.isBlank() || name.length() > 128) {
            throw new IllegalArgumentException("客户端名称不能为空且不超过 128 字符");
        }
        if (clientMapper.selectById(id) != null) {
            throw new IllegalArgumentException("客户端已存在：" + id);
        }
        CallerAuthStrategy strategy = strategyRegistry.require(AUTH_CLIENT_SECRET);
        CallerAuthStrategy.IssuedSecret issued = strategy.issueSecret()
                .orElseThrow(() -> new IllegalStateException("调用方认证策略不支持签发密钥：" + AUTH_CLIENT_SECRET));
        LocalDateTime now = LocalDateTime.now();
        ApiClient client = new ApiClient();
        client.setClientId(id);
        client.setName(name.strip());
        client.setAuthType(strategy.authType());
        client.setSecretHash(issued.hash());
        client.setEnabled(ApiClient.STATUS_ENABLED);
        client.setCreatedAt(now);
        client.setUpdatedAt(now);
        clientMapper.insert(client);
        return new CreatedClient(view(client), issued.plaintext());
    }

    @Override
    public PageResult<ClientView> page(PageQuery page, String keyword, Boolean enabled) {
        QueryWrapper<ApiClient> query = new QueryWrapper<>();
        String k = QueryKeywords.normalized(keyword);
        if (!k.isEmpty()) {
            String like = QueryKeywords.likePattern(k.toLowerCase());
            query.and(w -> w.apply("LOWER(client_id) LIKE {0}", like)
                    .or().apply("LOWER(name) LIKE {0}", like));
        }
        if (enabled != null) {
            query.eq("enabled", enabled ? ApiClient.STATUS_ENABLED : 0);
        }
        long total = QueryKeywords.countOf(clientMapper.selectCount(query));
        if (total == 0) {
            return PageResult.of(List.of(), 0, page);
        }
        query.orderByAsc("client_id").last(page.limitClause());
        List<ClientView> items = clientMapper.selectList(query).stream()
                .map(this::view).toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public boolean setEnabled(String clientId, boolean enabled) {
        if (clientId == null || clientId.isBlank()) {
            return false;
        }
        ApiClient client = clientMapper.selectById(clientId);
        if (client == null) {
            return false;
        }
        boolean currentlyEnabled = client.getEnabled() != null && client.getEnabled() == ApiClient.STATUS_ENABLED;
        if (currentlyEnabled == enabled) {
            return true;
        }
        client.setEnabled(enabled ? ApiClient.STATUS_ENABLED : 0);
        client.setUpdatedAt(LocalDateTime.now());
        clientMapper.updateById(client);
        auditService.record(enabled ? "client.enable" : "client.disable", "client", clientId,
                (enabled ? "启用调用方 " : "停用调用方 ") + clientId + "（历史会话与用量保留）", null);
        return true;
    }

    @Override
    @Transactional
    public boolean delete(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return false;
        }
        ApiClient client = clientMapper.selectById(clientId);
        if (client == null) {
            return false;
        }
        CallerAuthStrategy strategy = strategyRegistry.find(client.getAuthType()).orElse(null);
        if (strategy == null || strategy.platformManaged()) {
            throw new IllegalArgumentException("平台内置调用方不能删除，只能停用");
        }
        if (client.getEnabled() != null && client.getEnabled() == ApiClient.STATUS_ENABLED) {
            throw new IllegalArgumentException("请先停用调用方再删除");
        }
        clientMapper.deleteById(clientId);
        auditService.record("client.delete", "client", clientId,
                "删除调用方 " + clientId + "（历史会话与用量保留）", null);
        return true;
    }

    private ClientView view(ApiClient client) {
        CallerAuthStrategy strategy = strategyRegistry.find(client.getAuthType()).orElse(null);
        return new ClientView(client.getClientId(), client.getName(),
                client.getAuthType(),
                strategy == null ? client.getAuthType() : strategy.label(),
                strategy != null && strategy.secretCredential(),
                strategy != null && !strategy.platformManaged(),
                client.getEnabled() != null && client.getEnabled() == ApiClient.STATUS_ENABLED,
                client.getSecretHash() != null && !client.getSecretHash().isBlank(),
                client.getCreatedAt());
    }
}
