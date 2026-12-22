package io.github.renhaowan.platform.gateway.registry.impl;

import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/** 来源配置命令的共享校验与归一规则，避免种子与命令服务各自维护一套。 */
final class SourceConfigSupport {

    private static final Set<String> SUPPORTED_FETCH_MODES = Set.of(
            SourceConnectionService.FETCH_NONE,
            SourceConnectionService.FETCH_REUSE,
            SourceConnectionService.FETCH_DEDICATED);

    private SourceConfigSupport() {
    }

    static boolean isPerUserTokenMode(String identityMode) {
        return OutboundIdentityMode.from(identityMode)
                .map(OutboundIdentityMode::usesUserToken)
                .orElse(false);
    }

    static String normalizeIdentityMode(String identityMode) {
        String mode = identityMode == null || identityMode.isBlank()
                ? SourceConnectionService.IDENTITY_DELEGATION_HEADER
                : identityMode.trim().toLowerCase(Locale.ROOT);
        if (OutboundIdentityMode.from(mode).isEmpty()) {
            throw new IllegalArgumentException("不支持的用户身份模式：" + identityMode);
        }
        return mode;
    }

    static String normalizeFetchMode(String fetchMode) {
        String mode = fetchMode == null || fetchMode.isBlank()
                ? SourceConnectionService.FETCH_NONE
                : fetchMode.trim().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_FETCH_MODES.contains(mode)) {
            throw new IllegalArgumentException("不支持的契约拉取认证方式：" + fetchMode);
        }
        return mode;
    }

    static String normalizeHeaderName(String headerName) {
        String value = headerName == null || headerName.isBlank()
                ? SourceConnectionService.DEFAULT_ON_BEHALF_HEADER
                : headerName.trim();
        if (!value.matches("[A-Za-z0-9-]{1,64}")) {
            throw new IllegalArgumentException("代表用户头名只允许字母、数字和连字符，最长 64");
        }
        return value;
    }

    static String normalizeUserTokenHeaderName(String headerName) {
        String value = headerName == null || headerName.isBlank()
                ? SourceConnectionService.DEFAULT_USER_TOKEN_HEADER : headerName.trim();
        if (!value.matches("[A-Za-z0-9-]{1,64}")) {
            throw new IllegalArgumentException("个人令牌请求头名只允许字母、数字和连字符，最长 64");
        }
        return value;
    }

    static String normalizeUserTokenPrefix(String prefix) {
        if (prefix == null) {
            return SourceConnectionService.DEFAULT_USER_TOKEN_PREFIX;
        }
        if (prefix.length() > 64) {
            throw new IllegalArgumentException("个人令牌前缀最长 64 字符");
        }
        return prefix;
    }

    static void validateKey(String key, String field) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空（来源标识必须稳定且唯一）");
        }
        if (!key.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new IllegalArgumentException(field + " 只允许字母、数字、点、下划线和连字符，最长 128");
        }
    }

    static void validateUrl(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("契约地址不合法：" + url);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("契约地址必须是 http(s) URL：" + url);
        }
    }

    static void validateHttpUrl(String url, String label) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(label + "不合法：" + url);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException(label + "必须是 http(s) URL：" + url);
        }
    }

    static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
