package io.github.renhaowan.platform.gateway.forward.identity.impl;

import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentity;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityStrategy;
import org.springframework.stereotype.Component;

/** 每用户令牌模式：不查用户映射、不携带代表用户头，凭平台用户 id 解析个人令牌。 */
@Component
public class PerUserTokenIdentityStrategy implements OutboundIdentityStrategy {

    @Override
    public OutboundIdentityMode mode() {
        return OutboundIdentityMode.PER_USER_TOKEN;
    }

    @Override
    public Resolution resolve(String sourceKey, SourceConnection connection, UserPrincipal user) {
        return Resolution.ok(OutboundIdentity.perUserToken(user == null ? null : user.uid()));
    }
}
