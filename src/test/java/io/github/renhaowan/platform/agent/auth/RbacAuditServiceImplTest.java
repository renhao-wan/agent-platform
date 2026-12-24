package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.impl.RbacAuditServiceImpl;
import io.github.renhaowan.platform.agent.auth.entity.RbacAuditLog;
import io.github.renhaowan.platform.agent.auth.mapper.RbacAuditLogMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RbacAuditServiceImplTest {

    @Mock
    private RbacAuditLogMapper mapper;

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    @Test
    void recordCapturesActorFromContext() {
        UserContext.set(UserPrincipal.platformOnly(1L, "admin", Set.of("ADMIN"), Set.of("*")));
        RbacAuditServiceImpl service = new RbacAuditServiceImpl(mapper);

        service.record("role.create", "role", "reviewer", "新建角色", null);

        ArgumentCaptor<RbacAuditLog> captor = ArgumentCaptor.forClass(RbacAuditLog.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getActorUid()).isEqualTo(1L);
        assertThat(captor.getValue().getActorUsername()).isEqualTo("admin");
        assertThat(captor.getValue().getAction()).isEqualTo("role.create");
    }

    @Test
    void recordWithoutActorUsesSystemActorInsteadOfBeingDropped() {
        new RbacAuditServiceImpl(mapper).record("role.create", "role", "reviewer", "启动种子", null);

        ArgumentCaptor<RbacAuditLog> captor = ArgumentCaptor.forClass(RbacAuditLog.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getActorUid()).isEqualTo(0L);
        assertThat(captor.getValue().getActorUsername()).isEqualTo("system");
        assertThat(captor.getValue().getAction()).isEqualTo("role.create");
    }

    @Test
    void pageMapsRowsAndTotal() {
        RbacAuditLog row = new RbacAuditLog();
        row.setId(9L);
        row.setActorUid(1L);
        row.setActorUsername("admin");
        row.setAction("role.delete");
        row.setTargetType("role");
        row.setTargetId("reviewer");
        row.setSummary("删除角色");
        when(mapper.selectCount(null)).thenReturn(1L);
        when(mapper.selectList(any())).thenReturn(List.of(row));

        PageResult<RbacAuditService.AuditView> result =
                new RbacAuditServiceImpl(mapper).page(PageQuery.of(1, 20));

        assertThat(result.total()).isEqualTo(1L);
        assertThat(result.items()).singleElement()
                .satisfies(view -> assertThat(view.actorUsername()).isEqualTo("admin"));
    }

    @Test
    void diffSerialisesBeforeAndAfter() {
        String detail = RbacAuditService.diff(Set.of("a:b"), Set.of("a:b", "a:c"));

        assertThat(detail).contains("before").contains("after").contains("a:c");
    }
}
