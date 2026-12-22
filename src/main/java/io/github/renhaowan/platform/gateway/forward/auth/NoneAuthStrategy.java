package io.github.renhaowan.platform.gateway.forward.auth;

import java.util.Map;
import org.springframework.stereotype.Component;

/** 显式匿名策略：不附加任何鉴权材料；来源必须显式选择它，缺凭证不会被当作匿名。 */
@Component
public class NoneAuthStrategy implements AuthStrategy {

    public static final String TYPE = "none";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public Map<String, String> normalizePublicConfig(Map<String, String> input, String label) {
        return Map.of();
    }

    @Override
    public Map<String, String> normalizeSecretConfig(Map<String, String> input, String label) {
        return Map.of();
    }

    @Override
    public AuthResult apply(AuthContext context) {
        return AuthResult.none();
    }
}
