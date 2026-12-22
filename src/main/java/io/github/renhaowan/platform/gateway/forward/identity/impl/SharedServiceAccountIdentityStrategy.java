package io.github.renhaowan.platform.gateway.forward.identity.impl;

import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentity;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityStrategy;
import org.springframework.stereotype.Component;

/** 共享服务账号模式：不查用户映射、不携带代表用户头。 */
@Component
public class SharedServiceAccountIdentityStrategy implements OutboundIdentityStrategy {

    @Override
    public OutboundIdentityMode mode() {
        return OutboundIdentityMode.SHARED_SERVICE_ACCOUNT;
    }

    @Override
    public Resolution resolve(String sourceKey, SourceConnection connection, UserPrincipal user) {
        return Resolution.ok(OutboundIdentity.sharedServiceAccount(user == null ? null : user.uid()));
    }
}
