package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 每用户令牌策略：令牌来自当前平台用户在该来源绑定的个人令牌（不是来源级连接凭证）。
 * <p>
 * 令牌解析、有效性与 401 失效标记由转发器编排；本策略只负责把令牌按来源配置的请求头名与前缀
 * 写入鉴权材料。缺失令牌或配置不完整一律 fail-closed。不支持刷新（刷新逻辑不放在 apply 里）。
 */
@Component
public class PerUserTokenAuthStrategy implements AuthStrategy {

    public static final String TYPE = "per-user-token";
    public static final String CONFIG_HEADER_NAME = "headerName";
    public static final String CONFIG_TOKEN_PREFIX = "tokenPrefix";
    public static final String CONFIG_TOKEN = "token";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public boolean supportsSourceCredential() {
        return false;
    }

    @Override
    public AuthResult apply(AuthContext context) {
        String token = context.secretConfig().get(CONFIG_TOKEN);
        if (token == null || token.isBlank()) {
            return AuthResult.failure("缺少个人令牌");
        }
        String headerName = context.publicConfig().get(CONFIG_HEADER_NAME);
        if (headerName == null || headerName.isBlank()) {
            headerName = "Authorization";
        }
        String prefix = context.publicConfig().containsKey(CONFIG_TOKEN_PREFIX)
                ? context.publicConfig().get(CONFIG_TOKEN_PREFIX) : "Bearer ";
        if (prefix == null) {
            prefix = "";
        }
        return AuthResult.ok(Map.of(headerName.trim(), prefix + token));
    }
}
