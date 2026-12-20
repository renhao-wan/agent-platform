package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.ApiClientService;
import io.github.renhaowan.platform.agent.auth.entity.ApiClient;
import io.github.renhaowan.platform.agent.auth.mapper.ApiClientMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.QueryKeywords;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ApiClientServiceImpl implements ApiClientService {

    private static final Pattern CLIENT_ID_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ApiClientMapper clientMapper;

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
    public boolean authenticate(String clientId, String clientSecret) {
        if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
            return false;
        }
        ApiClient client = clientMapper.selectById(clientId);
        if (client == null || client.getEnabled() == null || client.getEnabled() != ApiClient.STATUS_ENABLED) {
            return false;
        }
        if (client.getSecretHash() == null || client.getSecretHash().isBlank()) {
            return false;
        }
        return constantTimeEquals(client.getSecretHash(), hashSecret(clientSecret));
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
        String secret = generateSecret();
        LocalDateTime now = LocalDateTime.now();
        ApiClient client = new ApiClient();
        client.setClientId(id);
        client.setName(name.strip());
        client.setSecretHash(hashSecret(secret));
        client.setEnabled(ApiClient.STATUS_ENABLED);
        client.setCreatedAt(now);
        client.setUpdatedAt(now);
        clientMapper.insert(client);
        return new CreatedClient(view(client), secret);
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
                .map(ApiClientServiceImpl::view).toList();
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
        // 控制台登录不查 api_client，停用 console 没有任何效果只会误导管理员
        if (ApiClientService.CONSOLE_CLIENT_ID.equals(client.getClientId()) && !enabled) {
            throw new IllegalArgumentException("console 是控制台默认调用方，不能停用");
        }
        client.setEnabled(enabled ? ApiClient.STATUS_ENABLED : 0);
        client.setUpdatedAt(LocalDateTime.now());
        clientMapper.updateById(client);
        return true;
    }

    private static String generateSecret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hashSecret(String secret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 摘要值按字节做常量时间比较，避免逐字符比较的时序侧信道。 */
    private static boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private static ClientView view(ApiClient client) {
        return new ClientView(client.getClientId(), client.getName(),
                client.getEnabled() != null && client.getEnabled() == ApiClient.STATUS_ENABLED,
                client.getSecretHash() != null && !client.getSecretHash().isBlank(),
                client.getCreatedAt());
    }
}
