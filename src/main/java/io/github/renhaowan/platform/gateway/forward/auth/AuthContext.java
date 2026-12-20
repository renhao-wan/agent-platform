package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次出站请求的鉴权输入。
 * <p>
 * {@code config} 是当前持久化在来源/工具上的策略配置（静态头为 headerName/headerValue）；
 * {@code body} 是将要发送的 JSON 文本，签名类策略可用；{@code externalUserId} 供用户级
 * token 策略结合用户映射使用，不混进静态服务凭证。
 */
public record AuthContext(String sourceKey, String authType, String httpMethod,
                          String url, String body, String externalUserId,
                          Map<String, String> config) {

    public AuthContext {
        config = config == null || config.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(config));
    }

    /** 配置里可能有登录密码等敏感项，日志里只暴露键名。 */
    @Override
    public String toString() {
        return "AuthContext[sourceKey=" + sourceKey + ", authType=" + authType
                + ", httpMethod=" + httpMethod + ", url=" + url
                + ", externalUserId=" + externalUserId + ", configKeys=" + config.keySet() + "]";
    }
}
