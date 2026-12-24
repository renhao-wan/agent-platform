package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.IdentityCredentials;
import io.github.renhaowan.platform.agent.auth.IdentityProvider;
import io.github.renhaowan.platform.agent.auth.IdentityProviderRegistry;
import io.github.renhaowan.platform.agent.auth.UserIdentityService;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.UserIdentity;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserIdentityMapper;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 入站身份统一模型：本地身份随账号创建只读，外部身份按提供方能力手工绑定/解绑。 */
@ExtendWith(MockitoExtension.class)
class UserIdentityServiceImplTest {

    @Mock
    private UserIdentityMapper identityMapper;
    @Mock
    private AppUserMapper userMapper;

    private static IdentityProvider provider(String name, String label, boolean manualBinding) {
        return new IdentityProvider() {
            @Override
            public String provider() {
                return name;
            }

            @Override
            public String displayName() {
                return label;
            }

            @Override
            public boolean supportsManualBinding() {
                return manualBinding;
            }

            @Override
            public String manualBindingDisabledReason() {
                return label + "不支持手工绑定或解绑";
            }

            @Override
            public String externalIdHint() {
                return label + "用户标识提示";
            }

            @Override
            public List<String> identitiesForNewPlatformUser(String username) {
                return manualBinding ? List.of() : List.of(username);
            }

            @Override
            public Optional<String> verify(IdentityCredentials credentials) {
                return Optional.empty();
            }
        };
    }

    private UserIdentityServiceImpl service() {
        return new UserIdentityServiceImpl(identityMapper, userMapper, new IdentityProviderRegistry(List.of(
                provider("platform", "平台账号", false),
                provider("feishu", "飞书", true))));
    }

    private IdentityProvider lookupProvider(String name, String label, String displayName) {
        return new IdentityProvider() {
            @Override
            public String provider() {
                return name;
            }

            @Override
            public String displayName() {
                return label;
            }

            @Override
            public boolean supportsDisplayNameLookup() {
                return true;
            }

            @Override
            public Optional<String> resolveDisplayName(String externalUserId) {
                return Optional.of(displayName);
            }

            @Override
            public Optional<String> verify(IdentityCredentials credentials) {
                return Optional.empty();
            }
        };
    }

    private UserIdentityServiceImpl lookupService() {
        return new UserIdentityServiceImpl(identityMapper, userMapper, new IdentityProviderRegistry(List.of(
                provider("platform", "平台账号", false),
                lookupProvider("feishu", "飞书", "张三"))));
    }

    @Test
    void providersExposeLabelAndBindingMetadata() {
        List<UserIdentityService.ProviderView> providers = service().providers();

        assertThat(providers).containsExactly(
                new UserIdentityService.ProviderView("platform", "平台账号", false,
                        "平台账号不支持手工绑定或解绑", "平台账号用户标识提示", false, false),
                new UserIdentityService.ProviderView("feishu", "飞书", true,
                        null, "飞书用户标识提示", false, false));
    }

    @Test
    void localIdentityCannotBeManuallyBoundOrUnbound() {
        assertThatThrownBy(() -> service().bind("platform", "admin", 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("平台账号不支持手工绑定或解绑");
        assertThatThrownBy(() -> service().unbind("platform", "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("平台账号不支持手工绑定或解绑");
        verify(identityMapper, never()).insert(any(UserIdentity.class));
        verify(identityMapper, never()).delete(any(QueryWrapper.class));
    }

    @Test
    void unknownProviderIsRejected() {
        assertThatThrownBy(() -> service().bind("oidc", "sub-1", 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不支持的身份提供方");
    }

    @Test
    void externalIdentityCanBeBoundAndCreatesMappingRow() {
        AppUser user = new AppUser();
        user.setId(7L);
        user.setUsername("staff01");
        when(userMapper.selectById(7L)).thenReturn(user);
        when(identityMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);

        UserIdentityService.IdentityView view = service().bind("feishu", " ou_1 ", 7L);

        ArgumentCaptor<UserIdentity> captor = ArgumentCaptor.forClass(UserIdentity.class);
        verify(identityMapper).insert(captor.capture());
        assertThat(captor.getValue().getProvider()).isEqualTo("feishu");
        assertThat(captor.getValue().getExternalUserId()).isEqualTo("ou_1");
        assertThat(captor.getValue().getUserId()).isEqualTo(7L);
        assertThat(captor.getValue().getBoundVia()).isEqualTo(UserIdentity.BOUND_VIA_MANUAL);
        assertThat(view.externalUserId()).isEqualTo("ou_1");
        assertThat(view.username()).isEqualTo("staff01");
    }

    @Test
    void bindStoresDisplayNameSnapshotAndManualBoundVia() {
        AppUser user = new AppUser();
        user.setId(7L);
        user.setUsername("staff01");
        when(userMapper.selectById(7L)).thenReturn(user);
        when(identityMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);

        UserIdentityService.IdentityView view = lookupService().bind("feishu", "ou_1", 7L);

        ArgumentCaptor<UserIdentity> captor = ArgumentCaptor.forClass(UserIdentity.class);
        verify(identityMapper).insert(captor.capture());
        assertThat(captor.getValue().getDisplayName()).isEqualTo("张三");
        assertThat(captor.getValue().getBoundVia()).isEqualTo(UserIdentity.BOUND_VIA_MANUAL);
        assertThat(view.displayName()).isEqualTo("张三");
        assertThat(view.boundVia()).isEqualTo(UserIdentity.BOUND_VIA_MANUAL);
    }

    @Test
    void refreshProfileUpdatesDisplayNameFromProvider() {
        UserIdentity existing = new UserIdentity();
        existing.setId(3L);
        existing.setProvider("feishu");
        existing.setExternalUserId("ou_1");
        existing.setUserId(7L);
        when(identityMapper.selectOne(any(QueryWrapper.class))).thenReturn(existing);
        AppUser user = new AppUser();
        user.setId(7L);
        user.setUsername("staff01");
        when(userMapper.selectById(7L)).thenReturn(user);

        UserIdentityService.IdentityView view = lookupService().refreshProfile("feishu", "ou_1");

        verify(identityMapper).updateById(existing);
        assertThat(existing.getDisplayName()).isEqualTo("张三");
        assertThat(view.displayName()).isEqualTo("张三");
        assertThat(view.username()).isEqualTo("staff01");
    }

    @Test
    void externalIdentityCanBeUnbound() {
        when(identityMapper.delete(any(QueryWrapper.class))).thenReturn(1);

        assertThat(service().unbind("feishu", "ou_1")).isTrue();
        verify(identityMapper).delete(any(QueryWrapper.class));
    }

    @Test
    void provisioningCreatesOnlyProviderDeclaredIdentities() {
        service().provisionForNewPlatformUser(9L, "newbie");

        ArgumentCaptor<UserIdentity> captor = ArgumentCaptor.forClass(UserIdentity.class);
        verify(identityMapper).insert(captor.capture());
        assertThat(captor.getValue().getProvider()).isEqualTo("platform");
        assertThat(captor.getValue().getExternalUserId()).isEqualTo("newbie");
        assertThat(captor.getValue().getUserId()).isEqualTo(9L);
        assertThat(captor.getValue().getBoundVia()).isEqualTo(UserIdentity.BOUND_VIA_AUTO);
    }
}
