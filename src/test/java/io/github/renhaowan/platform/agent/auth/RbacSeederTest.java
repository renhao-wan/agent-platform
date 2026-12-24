package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.entity.BusinessRole;
import io.github.renhaowan.platform.agent.auth.entity.PlatformRole;
import io.github.renhaowan.platform.agent.auth.entity.UserBusinessRole;
import io.github.renhaowan.platform.agent.auth.entity.UserPlatformRole;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.BusinessRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.PlatformRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserBusinessRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserPlatformRoleMapper;
import java.util.LinkedHashSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 默认权限只种一次：管理员改过之后，重启不得把人工配置盖回去。 */
@ExtendWith(MockitoExtension.class)
class RbacSeederTest {

    @Mock
    private PlatformRoleMapper platformRoleMapper;
    @Mock
    private BusinessRoleMapper businessRoleMapper;
    @Mock
    private UserPlatformRoleMapper userPlatformRoleMapper;
    @Mock
    private UserBusinessRoleMapper userBusinessRoleMapper;
    @Mock
    private RbacService rbacService;
    @Mock
    private AppUserMapper userMapper;

    private RbacSeeder seeder() {
        return new RbacSeeder(platformRoleMapper, businessRoleMapper,
                userPlatformRoleMapper, userBusinessRoleMapper, rbacService, userMapper);
    }

    @Test
    void missingRolesAreCreatedWithDefaultsAndMarkedSeeded() {
        when(platformRoleMapper.selectById("ADMIN")).thenReturn(null);
        when(businessRoleMapper.selectById("BUSINESS_ADMIN")).thenReturn(null);

        seeder().run(null);

        ArgumentCaptor<PlatformRole> platformInserted = ArgumentCaptor.forClass(PlatformRole.class);
        verify(platformRoleMapper).insert(platformInserted.capture());
        assertThat(platformInserted.getValue().getCode()).isEqualTo("ADMIN");
        assertThat(platformInserted.getValue().getSeeded()).isZero();

        ArgumentCaptor<BusinessRole> businessInserted = ArgumentCaptor.forClass(BusinessRole.class);
        verify(businessRoleMapper, org.mockito.Mockito.times(1)).insert(businessInserted.capture());
        assertThat(businessInserted.getValue().getCode()).isEqualTo("BUSINESS_ADMIN");
        assertThat(businessInserted.getValue().getSeeded()).isZero();

        verify(rbacService).replacePlatformPermissions(eq("ADMIN"), eq(new LinkedHashSet<>(List.of("*"))));
        verify(rbacService).replaceBusinessPermissions(eq("BUSINESS_ADMIN"), eq(new LinkedHashSet<>(List.of("*"))));
        verify(rbacService, never()).replaceBusinessPermissions(eq("STAFF"), any());
        verify(platformRoleMapper).updateById(any(PlatformRole.class));
        verify(businessRoleMapper, org.mockito.Mockito.times(1)).updateById(any(BusinessRole.class));
    }

    @Test
    void alreadySeededRolesAreNeverOverwritten() {
        when(platformRoleMapper.selectById("ADMIN")).thenReturn(platformRole("ADMIN", 1));
        when(businessRoleMapper.selectById("BUSINESS_ADMIN")).thenReturn(businessRole("BUSINESS_ADMIN", 1));

        seeder().run(null);

        verify(platformRoleMapper, never()).insert(any(PlatformRole.class));
        verify(businessRoleMapper, never()).insert(any(BusinessRole.class));
        verify(rbacService, never()).replacePlatformPermissions(any(), any());
        verify(rbacService, never()).replaceBusinessPermissions(any(), any());
    }

    @Test
    void existingUnseededRoleGetsDefaults() {
        when(platformRoleMapper.selectById("ADMIN")).thenReturn(platformRole("ADMIN", 0));
        when(businessRoleMapper.selectById("BUSINESS_ADMIN")).thenReturn(businessRole("BUSINESS_ADMIN", 1));

        seeder().run(null);

        verify(rbacService).replacePlatformPermissions(eq("ADMIN"), any());
        verify(rbacService, never()).replaceBusinessPermissions(any(), any());
        verify(platformRoleMapper).updateById(any(PlatformRole.class));
    }

    @Test
    void bindsInitialRolesPerDomainOnlyWhenUserHasNoRoleInThatDomain() {
        when(platformRoleMapper.selectById("ADMIN")).thenReturn(platformRole("ADMIN", 1));
        when(businessRoleMapper.selectById("BUSINESS_ADMIN")).thenReturn(businessRole("BUSINESS_ADMIN", 1));
        AppUser admin = new AppUser();
        admin.setId(1L);
        admin.setUsername("admin");
        when(userMapper.selectOne(any())).thenReturn(admin, admin);
        when(userPlatformRoleMapper.selectCount(any())).thenReturn(0L);
        when(userBusinessRoleMapper.selectCount(any())).thenReturn(0L);

        seeder().run(null);

        verify(userMapper, org.mockito.Mockito.times(2)).selectOne(any());
        verify(userPlatformRoleMapper, org.mockito.Mockito.times(1)).insert(any(UserPlatformRole.class));
        verify(userBusinessRoleMapper, org.mockito.Mockito.times(1)).insert(any(UserBusinessRole.class));
    }

    private static PlatformRole platformRole(String code, int seeded) {
        PlatformRole role = new PlatformRole();
        role.setCode(code);
        role.setSeeded(seeded);
        return role;
    }

    private static BusinessRole businessRole(String code, int seeded) {
        BusinessRole role = new BusinessRole();
        role.setCode(code);
        role.setSeeded(seeded);
        return role;
    }
}
