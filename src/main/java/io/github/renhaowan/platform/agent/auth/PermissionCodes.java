package io.github.renhaowan.platform.agent.auth;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * 权限码格式与通配匹配的唯一实现。
 * <p>合法形式：{@code *}（全部）、{@code a:b} / {@code a:b:c}（具体码）、{@code a:*}（前缀通配）。
 * 工具治理配置的必需权限必须是具体权限码，不接受通配。
 */
public final class PermissionCodes {

    public static final String WILDCARD = "*";
    private static final Pattern CODE = Pattern.compile(
            "(\\*)|([a-z0-9][a-z0-9_-]*(:[a-z0-9][a-z0-9_-]*)+)|([a-z0-9][a-z0-9_-]*:\\*)");

    private PermissionCodes() {
    }

    public static boolean isValidPermission(String code) {
        return code != null && CODE.matcher(code).matches();
    }

    public static boolean isValidRequiredPermission(String code) {
        return code != null && CODE.matcher(code).matches()
                && !WILDCARD.equals(code) && !code.endsWith(":*");
    }

    public static boolean matches(String granted, String required) {
        if (granted == null || required == null || granted.isBlank() || required.isBlank()) {
            return false;
        }
        if (WILDCARD.equals(granted) || granted.equals(required)) {
            return true;
        }
        if (granted.endsWith(":*")) {
            return required.startsWith(granted.substring(0, granted.length() - 1));
        }
        return false;
    }

    public static boolean matchesAny(Set<String> granted, String required) {
        if (granted == null || required == null) {
            return false;
        }
        for (String code : granted) {
            if (matches(code, required)) {
                return true;
            }
        }
        return false;
    }
}
