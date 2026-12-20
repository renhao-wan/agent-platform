package io.github.renhaowan.platform.gateway.forward.auth;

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
    public AuthResult apply(AuthContext context) {
        return AuthResult.none();
    }
}
