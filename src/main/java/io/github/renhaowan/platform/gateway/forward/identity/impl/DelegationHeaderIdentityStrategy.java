package io.github.renhaowan.platform.gateway.forward.identity.impl;

import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentity;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityStrategy;
import io.github.renhaowan.platform.gateway.mapping.UserMappingService;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 代表用户头模式：按来源把平台用户映射为业务系统用户号，缺映射 fail-closed。 */
@Component
@RequiredArgsConstructor
public class DelegationHeaderIdentityStrategy implements OutboundIdentityStrategy {

    private final UserMappingService userMappingService;

    @Override
    public OutboundIdentityMode mode() {
        return OutboundIdentityMode.DELEGATION_HEADER;
    }

    @Override
    public Resolution resolve(String sourceKey, SourceConnection connection, UserPrincipal user) {
        if (user == null) {
            return Resolution.failure(mappingMissing(sourceKey));
        }
        Optional<String> externalUserId = userMappingService.findExternalUserId(sourceKey, user.uid());
        if (externalUserId.isEmpty() || externalUserId.get().isBlank()) {
            return Resolution.failure(mappingMissing(sourceKey));
        }
        return Resolution.ok(OutboundIdentity.delegation(externalUserId.get(), user.uid()));
    }

    private static String mappingMissing(String sourceKey) {
        return "未配置业务系统「" + sourceKey + "」的账号映射，请联系管理员";
    }
}
