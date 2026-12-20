package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 现有默认策略：把来源配置的静态服务凭证写入指定请求头。
 * <p>未配置 headerName 时不附加凭证，保持历史上"来源可不配凭证"的行为。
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
    public AuthResult apply(AuthContext context) {
        String name = context.config().get(CONFIG_HEADER_NAME);
        if (name == null || name.isBlank()) {
            return AuthResult.none();
        }
        String value = context.config().get(CONFIG_HEADER_VALUE);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(name, value == null ? "" : value);
        return AuthResult.ok(headers);
    }
}
