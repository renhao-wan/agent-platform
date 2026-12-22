package io.github.renhaowan.platform.gateway.mapping.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.entity.AppUser;
import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.mapping.UserMapping;
import io.github.renhaowan.platform.gateway.mapping.UserMappingMapper;
import io.github.renhaowan.platform.gateway.mapping.UserMappingService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 出站映射：单条增改删、唯一性约束与 CSV 批量导入。 */
@ExtendWith(MockitoExtension.class)
class UserMappingServiceImplTest {

    @Mock
    private UserMappingMapper mappingMapper;
    @Mock
    private AppUserMapper userMapper;
    @Mock
    private SourceConnectionService sourceConnectionService;

    @BeforeEach
    void defaultSourcesUseDelegationHeader() {
        lenient().when(sourceConnectionService.findConnection(anyString()))
                .thenAnswer(invocation -> Optional.of(connection(invocation.getArgument(0),
                        SourceConnectionService.IDENTITY_DELEGATION_HEADER)));
    }

    private UserMappingServiceImpl service() {
        return new UserMappingServiceImpl(mappingMapper, userMapper, sourceConnectionService);
    }

    private static SourceConnection connection(String sourceKey, String identityMode) {
        SourceConnection connection = SourceConnection.defaultFor(sourceKey);
        connection.setIdentityMode(identityMode);
        return connection;
    }

    private static AppUser user(long id, String username) {
        AppUser user = new AppUser();
        user.setId(id);
        user.setUsername(username);
        return user;
    }

    @Test
    void findReturnsMappedExternalIdAndEmptyWhenMissing() {
        UserMapping row = new UserMapping();
        row.setSourceKey("booking");
        row.setUserId(1L);
        row.setExternalUserId("101");
        when(mappingMapper.selectOne(any(QueryWrapper.class))).thenReturn(row);

        assertThat(service().findExternalUserId("booking", 1L)).contains("101");
        assertThat(service().findExternalUserId(null, 1L)).isEmpty();
    }

    @Test
    void upsertInsertsNewMappingForExistingPlatformUser() {
        when(userMapper.selectById(7L)).thenReturn(user(7L, "staff01"));
        when(mappingMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);

        UserMappingService.MappingView view = service().upsert("booking", 7L, " emp-7 ");

        ArgumentCaptor<UserMapping> captor = ArgumentCaptor.forClass(UserMapping.class);
        verify(mappingMapper).insert(captor.capture());
        assertThat(captor.getValue().getSourceKey()).isEqualTo("booking");
        assertThat(captor.getValue().getUserId()).isEqualTo(7L);
        assertThat(captor.getValue().getExternalUserId()).isEqualTo("emp-7");
        assertThat(view.externalUserId()).isEqualTo("emp-7");
    }

    @Test
    void upsertUpdatesExistingRowForSameUser() {
        when(userMapper.selectById(7L)).thenReturn(user(7L, "staff01"));
        UserMapping byExternal = null;
        UserMapping existing = new UserMapping();
        existing.setId(3L);
        existing.setSourceKey("booking");
        existing.setUserId(7L);
        existing.setExternalUserId("old");
        when(mappingMapper.selectOne(any(QueryWrapper.class))).thenReturn(byExternal, existing);

        service().upsert("booking", 7L, "new-ext");

        ArgumentCaptor<UserMapping> captor = ArgumentCaptor.forClass(UserMapping.class);
        verify(mappingMapper).updateById(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(3L);
        assertThat(captor.getValue().getExternalUserId()).isEqualTo("new-ext");
    }

    @Test
    void externalIdAlreadyBoundToAnotherUserIsRejected() {
        when(userMapper.selectById(7L)).thenReturn(user(7L, "staff01"));
        UserMapping other = new UserMapping();
        other.setSourceKey("booking");
        other.setUserId(9L);
        other.setExternalUserId("emp-1");
        when(mappingMapper.selectOne(any(QueryWrapper.class))).thenReturn(other);

        assertThatThrownBy(() -> service().upsert("booking", 7L, "emp-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已被其他平台用户绑定");
    }

    @Test
    void unknownPlatformUserIsRejected() {
        when(userMapper.selectById(99L)).thenReturn(null);

        assertThatThrownBy(() -> service().upsert("booking", 99L, "emp-99"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("平台用户不存在");
    }

    @Test
    void nonDelegationHeaderOrUnknownSourceIsRejected() {
        when(sourceConnectionService.findConnection("iot-pillot")).thenReturn(Optional.of(
                connection("iot-pillot", SourceConnectionService.IDENTITY_SHARED_SERVICE_ACCOUNT)));
        assertThatThrownBy(() -> service().upsert("iot-pillot", 7L, "emp-7"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未启用代表用户头身份模式");

        when(sourceConnectionService.findConnection("ghost")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service().upsert("ghost", 7L, "emp-7"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("来源不存在");
    }

    @Test
    void importCsvResolvesUsernameOrUidAndReportsBadRows() {
        when(userMapper.selectById(7L)).thenReturn(user(7L, "staff01"));
        when(userMapper.selectById(1L)).thenReturn(user(1L, "admin"));
        when(userMapper.selectOne(any(QueryWrapper.class))).thenAnswer(invocation -> {
            QueryWrapper<?> wrapper = invocation.getArgument(0);
            wrapper.getSqlSegment();
            return wrapper.getParamNameValuePairs().containsValue("admin") ? user(1L, "admin") : null;
        });
        when(mappingMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);

        String csv = """
                # source_key,用户标识,external_user_id
                source_key,user,external_user_id
                booking,admin,B-101
                expense,7,9001

                repair,ghost,R-1
                bad-row
                """;
        UserMappingService.ImportResult result = service().importCsv(csv);

        assertThat(result.imported()).isEqualTo(2);
        assertThat(result.errors()).hasSize(2);
        assertThat(result.errors().get(0)).contains("第 6 行").contains("平台用户不存在");
        assertThat(result.errors().get(1)).contains("第 7 行").contains("格式错误");
    }
}
