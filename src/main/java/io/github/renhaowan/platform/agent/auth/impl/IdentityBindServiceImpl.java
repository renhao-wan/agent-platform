package io.github.renhaowan.platform.agent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import io.github.renhaowan.platform.agent.auth.IdentityBindService;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import io.github.renhaowan.platform.agent.auth.IdentityProviderRegistry;
import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.TooManyLoginAttemptsException;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.IdentityBindCode;
import io.github.renhaowan.platform.agent.auth.entity.UserIdentity;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.IdentityBindCodeMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserIdentityMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 入站身份自助绑定：一次性链接签发、码校验与平台账号密码绑定（复用登录限流与密码校验）。 */
@Slf4j
@Service
public class IdentityBindServiceImpl implements IdentityBindService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String INVALID_LINK = "绑定链接已失效，请回到飞书重新发送消息获取新链接";

    private final IdentityBindCodeMapper codeMapper;
    private final UserIdentityMapper identityMapper;
    private final AppUserMapper userMapper;
    private final IdentityProviderRegistry providerRegistry;
    private final PasswordAuthenticator passwordAuthenticator;
    private final RbacAuditService auditService;
    private final String bindPageBaseUrl;
    private final long codeTtlSeconds;
    private final Clock clock;

    @Autowired
    public IdentityBindServiceImpl(IdentityBindCodeMapper codeMapper,
                                   UserIdentityMapper identityMapper,
                                   AppUserMapper userMapper,
                                   IdentityProviderRegistry providerRegistry,
                                   PasswordAuthenticator passwordAuthenticator,
                                   RbacAuditService auditService,
                                   @Value("${platform.user-token.bind-page-base-url:}") String bindPageBaseUrl,
                                   @Value("${platform.auth.identity-bind.code-ttl-seconds:600}") long codeTtlSeconds) {
        this(codeMapper, identityMapper, userMapper, providerRegistry, passwordAuthenticator,
                auditService, bindPageBaseUrl, codeTtlSeconds, Clock.systemDefaultZone());
    }

    IdentityBindServiceImpl(IdentityBindCodeMapper codeMapper,
                            UserIdentityMapper identityMapper,
                            AppUserMapper userMapper,
                            IdentityProviderRegistry providerRegistry,
                            PasswordAuthenticator passwordAuthenticator,
                            RbacAuditService auditService,
                            String bindPageBaseUrl,
                            long codeTtlSeconds,
                            Clock clock) {
        this.codeMapper = codeMapper;
        this.identityMapper = identityMapper;
        this.userMapper = userMapper;
        this.providerRegistry = providerRegistry;
        this.passwordAuthenticator = passwordAuthenticator;
        this.auditService = auditService;
        this.bindPageBaseUrl = bindPageBaseUrl;
        this.codeTtlSeconds = codeTtlSeconds;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Optional<String> issueBindLink(String providerName, String externalUserId) {
        if (externalUserId == null || externalUserId.isBlank()) {
            throw new IllegalArgumentException("缺少外部用户标识");
        }
        String base = normalizeBaseUrl(bindPageBaseUrl);
        if (base.isEmpty()) {
            return Optional.empty();
        }
        IdentityProvider provider = providerRegistry.find(providerName == null ? "" : providerName.strip())
                .orElseThrow(() -> new IllegalArgumentException("不支持的身份提供方：" + providerName));
        String external = externalUserId.strip();
        String code = randomCode();
        LocalDateTime now = now();
        codeMapper.delete(new QueryWrapper<IdentityBindCode>()
                .eq("provider", provider.provider()).eq("external_user_id", external).isNull("used_at"));
        IdentityBindCode row = new IdentityBindCode();
        row.setCodeHash(sha256(code));
        row.setProvider(provider.provider());
        row.setExternalUserId(external);
        row.setCreatedAt(now);
        row.setExpiresAt(now.plusSeconds(codeTtlSeconds));
        codeMapper.insert(row);
        return Optional.of(base + "/bind-account?code=" + code);
    }

    @Override
    public BindCodeView inspect(String code) {
        IdentityBindCode row = requireUsableCode(code);
        IdentityProvider provider = providerRegistry.find(row.getProvider()).orElse(null);
        return new BindCodeView(row.getProvider(),
                provider == null ? row.getProvider() : provider.displayName(), row.getExpiresAt());
    }

    @Override
    @Transactional
    public BindResult bind(String code, String username, String password) {
        IdentityBindCode row = requireUsableCode(code);
        PasswordAuthenticator.Result auth;
        try {
            auth = passwordAuthenticator.authenticate(username, password);
        } catch (TooManyLoginAttemptsException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        if (auth.outcome() == PasswordAuthenticator.Outcome.INVALID_CREDENTIALS) {
            throw new IllegalArgumentException("用户名或密码错误");
        }
        if (auth.outcome() == PasswordAuthenticator.Outcome.DISABLED) {
            throw new IllegalArgumentException("平台账号已停用，请联系管理员");
        }
        AppUser user = auth.user();
        IdentityProvider provider = providerRegistry.find(row.getProvider())
                .orElseThrow(() -> new IllegalArgumentException("不支持的身份提供方：" + row.getProvider()));
        LocalDateTime now = now();
        int consumed = codeMapper.update(null, new UpdateWrapper<IdentityBindCode>()
                .eq("id", row.getId()).isNull("used_at").gt("expires_at", now).set("used_at", now));
        if (consumed == 0) {
            throw new IllegalArgumentException(INVALID_LINK);
        }
        String resolvedName = provider.resolveDisplayName(row.getExternalUserId()).orElse(null);
        UserIdentity existing = identityMapper.selectOne(new QueryWrapper<UserIdentity>()
                .eq("provider", row.getProvider()).eq("external_user_id", row.getExternalUserId()));
        Long previousUserId = existing == null ? null : existing.getUserId();
        if (existing == null) {
            UserIdentity created = new UserIdentity();
            created.setProvider(row.getProvider());
            created.setExternalUserId(row.getExternalUserId());
            created.setUserId(user.getId());
            created.setDisplayName(resolvedName);
            created.setBoundVia(UserIdentity.BOUND_VIA_SELF);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            identityMapper.insert(created);
        } else {
            existing.setUserId(user.getId());
            existing.setBoundVia(UserIdentity.BOUND_VIA_SELF);
            if (resolvedName != null) {
                existing.setDisplayName(resolvedName);
            }
            existing.setUpdatedAt(now);
            identityMapper.updateById(existing);
        }
        String previousUsername = previousUserId == null ? null : usernameOf(previousUserId);
        auditService.record("identity.self_bind", "identity",
                row.getProvider() + "/" + row.getExternalUserId(),
                "平台账号 " + user.getUsername() + " 自助绑定" + provider.displayName() + "身份"
                        + (previousUsername != null ? "（原平台账号 " + previousUsername + "）" : ""),
                previousUsername == null ? null
                        : RbacAuditService.diff(Map.of("previousUsername", previousUsername),
                                Map.of("username", user.getUsername())));
        log.info("平台账号 {} 已自助绑定入站身份 {}", user.getUsername(), row.getProvider());
        return new BindResult(user.getUsername());
    }

    private String usernameOf(Long userId) {
        AppUser user = userMapper.selectById(userId);
        return user == null ? null : user.getUsername();
    }

    private IdentityBindCode requireUsableCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException(INVALID_LINK);
        }
        IdentityBindCode row = codeMapper.selectOne(new QueryWrapper<IdentityBindCode>()
                .eq("code_hash", sha256(code.trim())));
        LocalDateTime now = now();
        if (row == null || row.getUsedAt() != null || row.getExpiresAt() == null
                || !row.getExpiresAt().isAfter(now)) {
            throw new IllegalArgumentException(INVALID_LINK);
        }
        return row;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private static String normalizeBaseUrl(String value) {
        String base = value == null ? "" : value.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    private static String randomCode() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
