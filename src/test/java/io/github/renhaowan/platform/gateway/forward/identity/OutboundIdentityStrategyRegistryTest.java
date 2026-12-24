package io.github.renhaowan.platform.gateway.forward.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.UserPrincipal;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.identity.impl.DelegationHeaderIdentityStrategy;
import io.github.renhaowan.platform.gateway.forward.identity.impl.PerUserTokenIdentityStrategy;
import io.github.renhaowan.platform.gateway.forward.identity.impl.SharedServiceAccountIdentityStrategy;
import io.github.renhaowan.platform.gateway.mapping.UserMappingService;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 出站身份策略：注册表完整性、代表用户头映射 fail-closed、共享与每用户模式不查映射。 */
class OutboundIdentityStrategyRegistryTest {

    private final UserMappingService mappingService = mock(UserMappingService.class);
    private final DelegationHeaderIdentityStrategy delegation =
            new DelegationHeaderIdentityStrategy(mappingService);

    private OutboundIdentityStrategyRegistry registry() {
        return new OutboundIdentityStrategyRegistry(List.of(
                delegation, new SharedServiceAccountIdentityStrategy(), new PerUserTokenIdentityStrategy()));
    }

    @Test
    void requiresAllModesAndRejectsDuplicates() {
        OutboundIdentityStrategyRegistry registry = registry();

        assertThat(registry.find(" PER-USER-TOKEN ")).isPresent();
        assertThat(registry.find(" ")).isEmpty();
        assertThat(registry.find("unknown")).isEmpty();

        assertThatThrownBy(() -> new OutboundIdentityStrategyRegistry(List.of(
                delegation, new SharedServiceAccountIdentityStrategy())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("per-user-token");
        assertThatThrownBy(() -> new OutboundIdentityStrategyRegistry(List.of(
                delegation, delegation, new SharedServiceAccountIdentityStrategy(),
                new PerUserTokenIdentityStrategy())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重复");
    }

    @Test
    void delegationModeResolvesExternalUserIdAndFailsClosedWhenMissing() {
        UserPrincipal user = UserPrincipal.businessOnly(42L, "STAFF", Set.of(), Set.of());
        SourceConnection connection = SourceConnection.defaultFor("booking");

        when(mappingService.findExternalUserId("booking", 42L)).thenReturn(Optional.of("ST-0042"));
        OutboundIdentityStrategy.Resolution found = delegation.resolve("booking", connection, user);
        assertThat(found.success()).isTrue();
        assertThat(found.identity().mode()).isEqualTo(OutboundIdentityMode.DELEGATION_HEADER);
        assertThat(found.identity().onBehalfOfUserId()).isEqualTo("ST-0042");
        assertThat(found.identity().platformUserId()).isEqualTo(42L);

        when(mappingService.findExternalUserId("booking", 42L)).thenReturn(Optional.empty());
        OutboundIdentityStrategy.Resolution missing = delegation.resolve("booking", connection, user);
        assertThat(missing.success()).isFalse();
        assertThat(missing.error()).contains("账号映射").contains("联系管理员");

        assertThat(delegation.resolve("booking", connection, null).error())
                .contains("账号映射").contains("联系管理员");
    }

    @Test
    void sharedAndPerUserModesNeverTouchUserMapping() {
        UserPrincipal user = UserPrincipal.businessOnly(42L, "STAFF", Set.of(), Set.of());
        SourceConnection connection = SourceConnection.defaultFor("booking");

        OutboundIdentity shared = new SharedServiceAccountIdentityStrategy()
                .resolve("booking", connection, user).identity();
        OutboundIdentity perUser = new PerUserTokenIdentityStrategy()
                .resolve("booking", connection, user).identity();

        assertThat(shared.mode()).isEqualTo(OutboundIdentityMode.SHARED_SERVICE_ACCOUNT);
        assertThat(shared.sendsOnBehalfHeader()).isFalse();
        assertThat(shared.platformUserId()).isEqualTo(42L);
        assertThat(perUser.mode()).isEqualTo(OutboundIdentityMode.PER_USER_TOKEN);
        assertThat(perUser.sendsOnBehalfHeader()).isFalse();
        assertThat(perUser.platformUserId()).isEqualTo(42L);
        verify(mappingService, never()).findExternalUserId("booking", 42L);
    }
}
