package io.github.renhaowan.platform.agent.auth.impl;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.agent.auth.RbacGuard;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserBusinessRoleMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserIdentityMapper;
import io.github.renhaowan.platform.agent.auth.mapper.UserPlatformRoleMapper;
import io.github.renhaowan.platform.agent.memory.impl.ChatHistoryCleaner;
import io.github.renhaowan.platform.feishu.mapper.FeishuConversationMapper;
import io.github.renhaowan.platform.gateway.mapping.UserMappingMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenBindCodeMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenOAuthStateMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class UserDeletionServiceTest {

    private final AppUserMapper userMapper = mock(AppUserMapper.class);
    private final UserPlatformRoleMapper userPlatformRoleMapper = mock(UserPlatformRoleMapper.class);
    private final UserBusinessRoleMapper userBusinessRoleMapper = mock(UserBusinessRoleMapper.class);
    private final UserIdentityMapper userIdentityMapper = mock(UserIdentityMapper.class);
    private final UserMappingMapper userMappingMapper = mock(UserMappingMapper.class);
    private final UserTokenMapper userTokenMapper = mock(UserTokenMapper.class);
    private final UserTokenBindCodeMapper bindCodeMapper = mock(UserTokenBindCodeMapper.class);
    private final UserTokenOAuthStateMapper oauthStateMapper = mock(UserTokenOAuthStateMapper.class);
    private final FeishuConversationMapper feishuConversationMapper = mock(FeishuConversationMapper.class);
    private final ChatHistoryCleaner historyCleaner = mock(ChatHistoryCleaner.class);
    private final RbacGuard rbacGuard = mock(RbacGuard.class);
    private final RbacAuditService auditService = mock(RbacAuditService.class);

    private UserDeletionService service() {
        return new UserDeletionService(userMapper, userPlatformRoleMapper, userBusinessRoleMapper,
                userIdentityMapper, userMappingMapper, userTokenMapper, bindCodeMapper, oauthStateMapper,
                feishuConversationMapper, historyCleaner, rbacGuard, auditService);
    }

    private static AppUser user(long id, String username, int status) {
        AppUser user = new AppUser();
        user.setId(id);
        user.setUsername(username);
        user.setStatus(status);
        return user;
    }

    @Test
    void deletesDisabledUserAndCascadesPersonalDataWithAudit() {
        when(userMapper.selectById(2L)).thenReturn(user(2L, "staff01", 0));
        when(historyCleaner.deleteByUser(2L)).thenReturn(new ChatHistoryCleaner.DeletionResult(1, 10, 2));

        boolean deleted = service().delete(2L, 1L);

        org.assertj.core.api.Assertions.assertThat(deleted).isTrue();
        verify(historyCleaner).deleteByUser(2L);
        verify(userPlatformRoleMapper).delete(any());
        verify(userBusinessRoleMapper).delete(any());
        verify(userIdentityMapper).delete(any());
        verify(userMappingMapper).delete(any());
        verify(userTokenMapper).delete(any());
        verify(bindCodeMapper).delete(any());
        verify(oauthStateMapper).delete(any());
        verify(feishuConversationMapper).delete(any());
        verify(userMapper).deleteById(2L);
        ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
        verify(auditService).record(eq("user.delete"), eq("user"), eq("2"), summary.capture(), eq(null));
        org.assertj.core.api.Assertions.assertThat(summary.getValue())
                .contains("staff01").contains("1");
    }

    @Test
    void rejectsMissingEnabledSelfAndLastManager() {
        when(userMapper.selectById(9L)).thenReturn(null);
        org.assertj.core.api.Assertions.assertThat(service().delete(9L, 1L)).isFalse();

        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin", AppUser.STATUS_ENABLED));
        assertThatThrownBy(() -> service().delete(1L, 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("当前登录账号");

        when(userMapper.selectById(2L)).thenReturn(user(2L, "staff01", AppUser.STATUS_ENABLED));
        assertThatThrownBy(() -> service().delete(2L, 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("先停用");
        verify(userMapper, never()).deleteById(2L);

        when(userMapper.selectById(3L)).thenReturn(user(3L, "manager", 0));
        org.mockito.Mockito.doThrow(new IllegalArgumentException("至少保留一个启用的用户拥有 admin:rbac 权限"))
                .when(rbacGuard).assertDisableKeepsManager(3L);
        assertThatThrownBy(() -> service().delete(3L, 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("admin:rbac");
        verify(userMapper, never()).deleteById(3L);
    }
}
