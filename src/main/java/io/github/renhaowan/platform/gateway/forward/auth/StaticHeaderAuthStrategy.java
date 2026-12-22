package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 静态服务凭证头策略：公开配置 {@code headerName}，敏感配置 {@code headerValue}。
 * 未正确配置时 fail-closed，不静默匿名发送；需要匿名访问请显式选择 {@link NoneAuthStrategy}。
 */
@Component
public class StaticHeaderAuthStrategy implements AuthStrategy {

    public static final String TYPE = AuthStrategy.DEFAULT_TYPE;
    public static final String CONFIG_HEADER_NAME = "headerName";
    public static final String CONFIG_HEADER_VALUE = "headerValue";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public Map<String, String> normalizePublicConfig(Map<String, String> input, String label) {
        String headerName = input == null ? null : input.get(CONFIG_HEADER_NAME);
        if (headerName == null || headerName.isBlank()) {
            throw new IllegalArgumentException(label + "的 headerName 不能为空");
        }
        return Map.of(CONFIG_HEADER_NAME, headerName.trim());
    }

    @Override
    public Map<String, String> normalizeSecretConfig(Map<String, String> input, String label) {
        String headerValue = input == null ? null : input.get(CONFIG_HEADER_VALUE);
        if (headerValue == null || headerValue.isBlank()) {
            throw new IllegalArgumentException(label + "的 headerValue 不能为空");
        }
        return Map.of(CONFIG_HEADER_VALUE, headerValue);
    }

    @Override
    public AuthResult apply(AuthContext context) {
        String name = context.publicConfig().get(CONFIG_HEADER_NAME);
        if (name == null || name.isBlank()) {
            return AuthResult.failure("静态凭证头未配置 headerName");
        }
        String value = context.secretConfig().get(CONFIG_HEADER_VALUE);
        if (value == null) {
            return AuthResult.failure("静态凭证头未配置 headerValue");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(name.trim(), value);
        return AuthResult.ok(headers);
    }
}
