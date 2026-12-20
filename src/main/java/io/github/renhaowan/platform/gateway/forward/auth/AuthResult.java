package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 鉴权策略的输出：要附加的请求头 / 查询参数，或失败原因。
 * <p>
 * 失败通过 {@link #failure(String)} 返回而不是抛出异常，转发层据此包装成
 * isError 文本回喂模型，保证 ReAct 循环不被单点鉴权失败打断。
 */
public record AuthResult(Map<String, String> headers, Map<String, String> queryParams, String error) {

    public AuthResult {
        headers = immutableCopy(headers);
        queryParams = immutableCopy(queryParams);
    }

    public static AuthResult none() {
        return new AuthResult(Map.of(), Map.of(), null);
    }

    public static AuthResult ok(Map<String, String> headers) {
        return new AuthResult(headers, Map.of(), null);
    }

    public static AuthResult ok(Map<String, String> headers, Map<String, String> queryParams) {
        return new AuthResult(headers, queryParams, null);
    }

    public static AuthResult failure(String error) {
        String message = error == null || error.isBlank() ? "未知鉴权错误" : error;
        return new AuthResult(Map.of(), Map.of(), message);
    }

    public boolean success() {
        return error == null;
    }

    private static Map<String, String> immutableCopy(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }
}
