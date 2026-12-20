package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次出站请求的鉴权输入。
 * <p>
 * {@code purpose} 区分同一来源下的调用凭证与契约拉取专用凭证（缓存令牌按来源 + 用途隔离）；
 * {@code publicConfig} 是来源连接凭证的非敏感配置（如静态头 headerName、登录地址）；
 * {@code secretConfig} 是解密后的敏感配置（如 headerValue、登录密码），只在内存中短暂存在。
 * 日志只暴露键名，不暴露值。
 */
public record AuthContext(String sourceKey, String purpose, String strategyType, String httpMethod,
                          String url, String body,
                          Map<String, String> publicConfig,
                          Map<String, String> secretConfig) {

    public AuthContext {
        publicConfig = immutableCopy(publicConfig);
        secretConfig = immutableCopy(secretConfig);
    }

    public AuthContext(String sourceKey, String strategyType, String httpMethod, String url, String body,
                       Map<String, String> publicConfig, Map<String, String> secretConfig) {
        this(sourceKey, null, strategyType, httpMethod, url, body, publicConfig, secretConfig);
    }

    private static Map<String, String> immutableCopy(Map<String, String> values) {
        return values == null || values.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /** 配置里可能有登录密码等敏感项，日志里只暴露键名。 */
    @Override
    public String toString() {
        return "AuthContext[sourceKey=" + sourceKey + ", purpose=" + purpose
                + ", strategyType=" + strategyType
                + ", httpMethod=" + httpMethod + ", url=" + url
                + ", publicKeys=" + publicConfig.keySet()
                + ", secretKeys=" + secretConfig.keySet() + "]";
    }
}
