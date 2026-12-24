package io.github.renhaowan.platform.gateway.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.auth.RbacAuditService;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.mapping.UserMappingMapper;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolDefinitionMapper;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenBindCodeMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenOAuthStateMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class SourcePurgeServiceTest {

    private final ToolSourceMapper sourceMapper = mock(ToolSourceMapper.class);
    private final ToolDefinitionMapper toolMapper = mock(ToolDefinitionMapper.class);
    private final SourceConnectionService connectionService = mock(SourceConnectionService.class);
    private final UserMappingMapper mappingMapper = mock(UserMappingMapper.class);
    private final UserTokenMapper userTokenMapper = mock(UserTokenMapper.class);
    private final UserTokenBindCodeMapper bindCodeMapper = mock(UserTokenBindCodeMapper.class);
    private final UserTokenOAuthStateMapper oauthStateMapper = mock(UserTokenOAuthStateMapper.class);
    private final RbacAuditService auditService = mock(RbacAuditService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);

    private SourcePurgeService service() {
        return new SourcePurgeService(sourceMapper, toolMapper, connectionService,
                mappingMapper, userTokenMapper, bindCodeMapper, oauthStateMapper, auditService, events);
    }

    private static ToolSource source(String key, String origin, String status) {
        ToolSource source = new ToolSource();
        source.setSourceKey(key);
        source.setOrigin(origin);
        source.setStatus(status);
        return source;
    }

    @Test
    void purgeRequiresRetiredAdminSource() {
        when(sourceMapper.selectById("missing")).thenReturn(null);
        org.assertj.core.api.Assertions.assertThat(service().purge("missing")).isFalse();

        when(sourceMapper.selectById("booking")).thenReturn(
                source("booking", ToolSource.ORIGIN_CONFIG, ToolSource.STATUS_RETIRED));
        assertThatThrownBy(() -> service().purge("booking"))
                .isInstanceOf(SourceConflictException.class)
                .hasMessageContaining("platform.gateway.sources");

        when(sourceMapper.selectById("active")).thenReturn(
                source("active", ToolSource.ORIGIN_ADMIN, ToolSource.STATUS_OK));
        assertThatThrownBy(() -> service().purge("active"))
                .isInstanceOf(SourceConflictException.class)
                .hasMessageContaining("先下线");
        verify(sourceMapper, never()).deleteById(org.mockito.ArgumentMatchers.anyString());
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    void purgeDeletesAllSourceDataPublishesEventsAndAudits() {
        when(sourceMapper.selectById("expense")).thenReturn(
                source("expense", ToolSource.ORIGIN_ADMIN, ToolSource.STATUS_RETIRED));
        when(toolMapper.delete(any())).thenReturn(3);
        when(mappingMapper.delete(any())).thenReturn(2);
        when(userTokenMapper.delete(any())).thenReturn(1);

        org.assertj.core.api.Assertions.assertThat(service().purge("expense")).isTrue();

        verify(toolMapper).delete(any());
        verify(mappingMapper).delete(any());
        verify(userTokenMapper).delete(any());
        verify(bindCodeMapper).delete(any());
        verify(oauthStateMapper).delete(any());
        verify(connectionService).purgeForSource("expense");
        verify(sourceMapper).deleteById("expense");

        verify(events).publishEvent(any(ToolCatalogChangedEvent.class));
        ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
        verify(auditService).record(eq("source.purge"), eq("source"), eq("expense"), summary.capture(), eq(null));
        org.assertj.core.api.Assertions.assertThat(summary.getValue()).contains("3").contains("2").contains("1");
    }
}
