package io.github.renhaowan.platform.gateway.registry;

import io.github.renhaowan.platform.common.PlatformToolNames;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 工具命名与稳定接口身份规则。
 * <p>
 * 模型可见名格式为 {@code <来源命名空间>__<动作>}，只使用小写字母、数字、下划线，
 * 最长 64 个字符；内部身份 {@link #operationKey(String, String)} 使用 HTTP 方法与归一化路径，
 * 不随 operationId 改名而变化，供契约对账匹配已有工具并保留管理员治理状态。
 */
public final class ToolNaming {

    public static final String SEPARATOR = "__";
    public static final int MAX_NAME_LENGTH = 64;
    private static final int MAX_NAMESPACE_LENGTH = 24;
    private static final int HASH_LENGTH = 8;

    private ToolNaming() {
    }

    /** 稳定接口身份：大写方法 + 归一化路径；路径参数名统一为 {}，忽略尾斜杠与重复斜杠。 */
    public static String operationKey(String httpMethod, String path) {
        String method = httpMethod == null ? "" : httpMethod.trim().toUpperCase(Locale.ROOT);
        String normalizedPath = path == null ? "" : path.trim();
        normalizedPath = normalizedPath.replaceAll("\\{[^/}]*}", "{}");
        normalizedPath = normalizedPath.replaceAll("/+", "/");
        if (normalizedPath.isEmpty()) {
            normalizedPath = "/";
        } else if (!normalizedPath.startsWith("/")) {
            normalizedPath = "/" + normalizedPath;
        }
        if (normalizedPath.length() > 1 && normalizedPath.endsWith("/")) {
            normalizedPath = normalizedPath.substring(0, normalizedPath.length() - 1);
        }
        return method + " " + normalizedPath;
    }

    /** 生成模型可见名：来源命名空间 + 动作；超长时截断并追加基于稳定身份的短哈希。 */
    public static String modelName(String sourceKey, String operationKey, String operationId,
                                   String httpMethod, String path) {
        String action = snake(operationId);
        if (action.isEmpty()) {
            action = snake((httpMethod == null ? "" : httpMethod) + "_" + (path == null ? "" : path));
        }
        if (action.isEmpty()) {
            action = "operation";
        }
        String base = namespace(sourceKey) + SEPARATOR + action;
        if (base.length() <= MAX_NAME_LENGTH) {
            return base;
        }
        return appendHash(base, stableHash(sourceKey, operationKey, HASH_LENGTH));
    }

    /** 同一来源内出现归一化重名时，为所有冲突项追加同样的稳定哈希后缀，保证结果与契约顺序无关。 */
    public static String disambiguate(String baseName, String sourceKey, String operationKey) {
        return appendHash(baseName, stableHash(sourceKey, operationKey, HASH_LENGTH));
    }

    static String namespace(String sourceKey) {
        String namespace = snake(sourceKey);
        if (namespace.isEmpty()) {
            namespace = "source";
        }
        if (PlatformToolNames.NAMESPACE.equals(namespace)) {
            namespace = namespace + "_" + sha256(sourceKey == null ? "" : sourceKey).substring(0, 6);
        }
        if (namespace.length() > MAX_NAMESPACE_LENGTH) {
            namespace = trimUnderscores(namespace.substring(0, MAX_NAMESPACE_LENGTH))
                    + "_" + sha256(sourceKey == null ? "" : sourceKey).substring(0, 6);
        }
        return namespace;
    }

    private static String snake(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String value = raw.replaceAll("\\{([^/}]*)}", "$1");
        value = value.replaceAll("([a-z0-9])([A-Z])", "$1_$2");
        value = value.replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2");
        return trimUnderscores(value.replaceAll("[^A-Za-z0-9]+", "_").toLowerCase(Locale.ROOT));
    }

    private static String appendHash(String baseName, String hash) {
        String suffix = "_" + hash;
        if (baseName.endsWith(suffix)) {
            return baseName;
        }
        int maxBaseLength = MAX_NAME_LENGTH - suffix.length();
        String prefix = baseName.length() <= maxBaseLength
                ? baseName
                : trimUnderscores(baseName.substring(0, maxBaseLength));
        if (prefix.isEmpty()) {
            prefix = "tool";
        }
        return prefix + suffix;
    }

    private static String stableHash(String sourceKey, String operationKey, int length) {
        String seed = (sourceKey == null ? "" : sourceKey) + "\n" + (operationKey == null ? "" : operationKey);
        return sha256(seed).substring(0, length);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String trimUnderscores(String value) {
        return value == null ? "" : value.replaceAll("^_+|_+$", "");
    }
}
