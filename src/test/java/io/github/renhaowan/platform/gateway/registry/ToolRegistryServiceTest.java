package io.github.renhaowan.platform.gateway.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.impl.ContractHashes;
import io.github.renhaowan.platform.gateway.registry.impl.ToolRegistryServiceImpl;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolDefinitionMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ToolRegistryServiceTest {

    private final ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
    private final ToolRegistryService service = new ToolRegistryServiceImpl(mapper);

    private ToolDefinition tool(String name) {
        ToolDefinition tool = new ToolDefinition();
        tool.setGatewayId("gw1");
        tool.setName(name);
        tool.setHttpMethod("GET");
        tool.setUrlTemplate("http://h/" + name);
        tool.setDescription("查询 " + name);
        tool.setInputSchema("{\"type\":\"object\",\"properties\":{}}");
        tool.setContractRequireConfirm(0);
        tool.setCreatedAt(LocalDateTime.now());
        return tool;
    }

    /** 已落库版本：契约字段与入参一致，可按需覆盖状态字段。 */
    private ToolDefinition stored(ToolDefinition desired, String sourceKey) {
        ToolDefinition old = tool(desired.getName());
        old.setId(42L);
        old.setSourceKey(sourceKey);
        old.setContractRequiredPermission(desired.getContractRequiredPermission());
        old.setContractRequireConfirm(desired.getContractRequireConfirm());
        old.setContractHash(ContractHashes.of(desired));
        old.setPresent(1);
        old.setEnabled(1);
        old.setPermissionOverridden(0);
        old.setConfirmOverridden(0);
        old.setRequiredPermission(null);
        old.setRequireConfirm(0);
        old.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        return old;
    }

    private void stubSelects(List<ToolDefinition> existingForSource) {
        when(mapper.selectList(any(QueryWrapper.class))).thenReturn(existingForSource);
    }

    @Test
    void snapshotInsertsNewToolsWithSourceAndFingerprint() {
        when(mapper.selectList(any(QueryWrapper.class))).thenReturn(List.of(), List.of());

        ToolDefinition desired = tool("search_rooms");
        ToolRegistryService.SnapshotResult result =
                service.applySnapshot("gw1", "booking", List.of(desired));

        assertThat(result.added()).isEqualTo(1);
        ArgumentCaptor<ToolDefinition> captor = ArgumentCaptor.forClass(ToolDefinition.class);
        verify(mapper).insert(captor.capture());
        ToolDefinition inserted = captor.getValue();
        assertThat(inserted.getSourceKey()).isEqualTo("booking");
        assertThat(inserted.getPresent()).isEqualTo(1);
        // 全量导入不等于全量开放：新工具默认禁用，等待管理员启用并配置治理策略
        assertThat(inserted.getEnabled()).isZero();
        assertThat(inserted.getPermissionOverridden()).isZero();
        assertThat(inserted.getConfirmOverridden()).isZero();
        assertThat(inserted.getContractHash()).isEqualTo(ContractHashes.of(desired));
    }

    @Test
    void identicalContractIsNotRewritten() {
        ToolDefinition desired = tool("search_rooms");
        ToolDefinition old = stored(desired, "booking");
        when(mapper.selectList(any(QueryWrapper.class))).thenReturn(List.of(old), List.of(old));

        ToolRegistryService.SnapshotResult result =
                service.applySnapshot("gw1", "booking", List.of(desired));

        assertThat(result.unchanged()).isEqualTo(1);
        assertThat(result.added()).isZero();
        verify(mapper, never()).insert(any(ToolDefinition.class));
        verify(mapper, never()).updateById(any(ToolDefinition.class));
    }

    @Test
    void contractChangeUpdatesButKeepsManualGovernanceState() {
        ToolDefinition desired = tool("search_rooms");
        desired.setDescription("查询可用会议室（新描述）");
        ToolDefinition old = stored(tool("search_rooms"), "booking");
        old.setEnabled(0);
        old.setPermissionOverridden(1);
        old.setRequiredPermission("iot:read");
        old.setConfirmOverridden(1);
        old.setRequireConfirm(1);
        when(mapper.selectList(any(QueryWrapper.class))).thenReturn(List.of(old), List.of(old));

        ToolRegistryService.SnapshotResult result =
                service.applySnapshot("gw1", "booking", List.of(desired));

        assertThat(result.updated()).isEqualTo(1);
        ArgumentCaptor<ToolDefinition> captor = ArgumentCaptor.forClass(ToolDefinition.class);
        verify(mapper).updateById(captor.capture());
        ToolDefinition written = captor.getValue();
        assertThat(written.getId()).isEqualTo(42L);
        assertThat(written.getEnabled()).isZero();
        assertThat(written.getPermissionOverridden()).isEqualTo(1);
        assertThat(written.getRequiredPermission()).isEqualTo("iot:read");
        assertThat(written.getConfirmOverridden()).isEqualTo(1);
        assertThat(written.getRequireConfirm()).isEqualTo(1);
        assertThat(written.getDescription()).isEqualTo("查询可用会议室（新描述）");
        assertThat(written.getCreatedAt()).isEqualTo(LocalDateTime.of(2026, 1, 1, 0, 0));
    }

    @Test
    void toolMissingFromContractIsSoftRetired() {
        ToolDefinition old = stored(tool("legacy_query"), "booking");
        stubSelects(List.of(old));

        ToolRegistryService.SnapshotResult result =
                service.applySnapshot("gw1", "booking", List.of());

        assertThat(result.stale()).isEqualTo(1);
        assertThat(result.staleNames()).containsExactly("legacy_query");
        ArgumentCaptor<ToolDefinition> captor = ArgumentCaptor.forClass(ToolDefinition.class);
        verify(mapper).updateById(captor.capture());
        assertThat(captor.getValue().getPresent()).isZero();
    }

    @Test
    void alreadyRetiredToolStaysRetired() {
        ToolDefinition old = stored(tool("legacy_query"), "booking");
        old.setPresent(0);
        stubSelects(List.of(old));

        ToolRegistryService.SnapshotResult result =
                service.applySnapshot("gw1", "booking", List.of());

        assertThat(result.stale()).isZero();
        verify(mapper, never()).updateById(any(ToolDefinition.class));
    }

    @Test
    void nameOwnedByAnotherLiveSourceAbortsWholeSnapshot() {
        ToolDefinition desired = tool("cancel_booking");
        ToolDefinition other = stored(desired, "expense");
        when(mapper.selectList(any(QueryWrapper.class))).thenReturn(List.of(), List.of(other));

        assertThatThrownBy(() -> service.applySnapshot("gw1", "booking", List.of(desired)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cancel_booking")
                .hasMessageContaining("expense");

        verify(mapper, never()).insert(any(ToolDefinition.class));
        verify(mapper, never()).updateById(any(ToolDefinition.class));
    }

    @Test
    void staleToolFromAnotherSourceCanBeTakenOver() {
        ToolDefinition desired = tool("cancel_booking");
        ToolDefinition retired = stored(desired, "expense");
        retired.setPresent(0);
        when(mapper.selectList(any(QueryWrapper.class)))
                .thenReturn(List.of(retired), List.of(retired));

        ToolRegistryService.SnapshotResult result =
                service.applySnapshot("gw1", "booking", List.of(desired));

        assertThat(result.updated()).isEqualTo(1);
        ArgumentCaptor<ToolDefinition> captor = ArgumentCaptor.forClass(ToolDefinition.class);
        verify(mapper).updateById(captor.capture());
        assertThat(captor.getValue().getSourceKey()).isEqualTo("booking");
        assertThat(captor.getValue().getPresent()).isEqualTo(1);
    }

    @Test
    void duplicateNameInsideOneContractIsRejectedBeforeAnyWrite() {
        when(mapper.selectList(any(QueryWrapper.class))).thenReturn(List.of());

        assertThatThrownBy(() -> service.applySnapshot("gw1", "booking",
                List.of(tool("search_rooms"), tool("search_rooms"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("契约内工具名重复");

        verify(mapper, never()).insert(any(ToolDefinition.class));
    }

    @Test
    void reservedPlatformToolNameAbortsWholeSnapshot() {
        when(mapper.selectList(any(QueryWrapper.class))).thenReturn(List.of());

        assertThatThrownBy(() -> service.applySnapshot("gw1", "booking",
                List.of(tool("recallHistory"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("recallHistory")
                .hasMessageContaining("保留名");

        verify(mapper, never()).insert(any(ToolDefinition.class));
    }

    @Test
    void newWriteToolWithoutContractPermissionIsRegisteredDisabledWithoutWarning() {
        when(mapper.selectList(any(QueryWrapper.class))).thenReturn(List.of(), List.of());
        ToolDefinition desired = tool("create_booking");
        desired.setHttpMethod("POST");

        ToolRegistryService.SnapshotResult result =
                service.applySnapshot("gw1", "booking", List.of(desired));

        assertThat(result.added()).isEqualTo(1);
        // 契约声明是可选的：权限由管理员在工具目录配置，不再对未声明的写接口告警
        assertThat(result.breakingChanges()).isEmpty();
        ArgumentCaptor<ToolDefinition> captor = ArgumentCaptor.forClass(ToolDefinition.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getEnabled()).isZero();
    }

    @Test
    void newReadToolWithoutPermissionIsNotReported() {
        when(mapper.selectList(any(QueryWrapper.class))).thenReturn(List.of(), List.of());

        ToolRegistryService.SnapshotResult result =
                service.applySnapshot("gw1", "booking", List.of(tool("search_rooms")));

        assertThat(result.breakingChanges()).isEmpty();
    }

    @Test
    void setEnabledTogglesOnlyEnabledFlag() {
        ToolDefinition old = tool("search_rooms");
        old.setId(42L);
        old.setEnabled(1);
        when(mapper.selectById(42L)).thenReturn(old);

        assertThat(service.setEnabled(42L, false)).isTrue();

        ArgumentCaptor<ToolDefinition> captor = ArgumentCaptor.forClass(ToolDefinition.class);
        verify(mapper).updateById(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(42L);
        assertThat(captor.getValue().getEnabled()).isZero();
        // 必须回写完整实体：description/requiredPermission/authHeader* 是 ALWAYS 策略的列，
        // 只带 id/enabled 的临时对象会把它们置 NULL（权限校验与服务凭证随之失效）
        assertThat(captor.getValue().getName()).isEqualTo("search_rooms");
        assertThat(captor.getValue().getDescription()).isEqualTo("查询 search_rooms");
        assertThat(captor.getValue().getUrlTemplate()).isEqualTo("http://h/search_rooms");
    }

    @Test
    void setEnabledReturnsFalseForUnknownTool() {
        when(mapper.selectById(99L)).thenReturn(null);

        assertThat(service.setEnabled(99L, true)).isFalse();
        verify(mapper, never()).updateById(any(ToolDefinition.class));
    }

    @Test
    void updatePolicyStoresManualPermissionAndConfirmOverrides() {
        ToolDefinition old = tool("cancel_booking");
        old.setId(42L);
        old.setEnabled(0);
        old.setContractRequiredPermission("booking:cancel");
        old.setContractRequireConfirm(0);
        old.setPermissionOverridden(0);
        old.setConfirmOverridden(0);
        when(mapper.selectById(42L)).thenReturn(old);

        var updated = service.updatePolicy(42L, new ToolRegistryService.ToolPolicyCommand(
                true, "manual", " iot:admin ", "manual", true));

        assertThat(updated).isPresent();
        ToolDefinition written = updated.get();
        assertThat(written.getEnabled()).isEqualTo(1);
        assertThat(written.getPermissionOverridden()).isEqualTo(1);
        assertThat(written.getRequiredPermission()).isEqualTo("iot:admin");
        assertThat(written.effectiveRequiredPermission()).isEqualTo("iot:admin");
        assertThat(written.getConfirmOverridden()).isEqualTo(1);
        assertThat(written.getRequireConfirm()).isEqualTo(1);
        assertThat(written.effectiveRequireConfirm()).isTrue();
        verify(mapper).updateById(written);
    }

    @Test
    void updatePolicyContractModeFallsBackToContractDeclarations() {
        ToolDefinition old = tool("cancel_booking");
        old.setId(42L);
        old.setContractRequiredPermission("booking:cancel");
        old.setContractRequireConfirm(1);
        old.setPermissionOverridden(1);
        old.setRequiredPermission("iot:admin");
        old.setConfirmOverridden(1);
        old.setRequireConfirm(0);
        when(mapper.selectById(42L)).thenReturn(old);

        var updated = service.updatePolicy(42L, new ToolRegistryService.ToolPolicyCommand(
                null, "contract", null, "contract", null));

        assertThat(updated).isPresent();
        ToolDefinition written = updated.get();
        assertThat(written.getPermissionOverridden()).isZero();
        assertThat(written.getRequiredPermission()).isNull();
        assertThat(written.effectiveRequiredPermission()).isEqualTo("booking:cancel");
        assertThat(written.getConfirmOverridden()).isZero();
        assertThat(written.effectiveRequireConfirm()).isTrue();
    }

    @Test
    void updatePolicyRejectsWildcardOrMalformedManualPermissionWithoutPersisting() {
        for (String invalid : List.of("*", "booking:*", "Bad Code")) {
            ToolDefinition old = tool("cancel_booking");
            old.setId(42L);
            when(mapper.selectById(42L)).thenReturn(old);

            assertThatThrownBy(() -> service.updatePolicy(42L,
                    new ToolRegistryService.ToolPolicyCommand(
                            true, "manual", invalid, "manual", true)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("权限码格式不合法");
        }
        verify(mapper, never()).updateById(any(ToolDefinition.class));
    }

    @Test
    void updatePolicyManualPermissionAcceptsConcreteCodeAndBlank() {
        ToolDefinition old = tool("cancel_booking");
        old.setId(42L);
        when(mapper.selectById(42L)).thenReturn(old);

        var updated = service.updatePolicy(42L,
                new ToolRegistryService.ToolPolicyCommand(
                        null, "manual", " booking:cancel ", null, null));
        assertThat(updated).isPresent();
        assertThat(updated.get().getPermissionOverridden()).isEqualTo(1);
        assertThat(updated.get().getRequiredPermission()).isEqualTo("booking:cancel");

        var cleared = service.updatePolicy(42L,
                new ToolRegistryService.ToolPolicyCommand(null, "manual", "   ", null, null));
        assertThat(cleared).isPresent();
        assertThat(cleared.get().getPermissionOverridden()).isEqualTo(1);
        assertThat(cleared.get().getRequiredPermission()).isNull();
        verify(mapper, org.mockito.Mockito.times(2)).updateById(any(ToolDefinition.class));
    }

    @Test
    void updatePolicyRejectsInvalidModeAndMissingManualConfirm() {
        ToolDefinition old = tool("cancel_booking");
        old.setId(42L);
        when(mapper.selectById(42L)).thenReturn(old);

        assertThatThrownBy(() -> service.updatePolicy(42L,
                new ToolRegistryService.ToolPolicyCommand(null, "guess", null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("permissionMode");
        assertThatThrownBy(() -> service.updatePolicy(42L,
                new ToolRegistryService.ToolPolicyCommand(null, null, null, "manual", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requireConfirm");
        verify(mapper, never()).updateById(any(ToolDefinition.class));
    }

    @Test
    void updatePolicyReturnsEmptyForUnknownTool() {
        when(mapper.selectById(99L)).thenReturn(null);

        assertThat(service.updatePolicy(99L, new ToolRegistryService.ToolPolicyCommand(
                true, null, null, null, null))).isEmpty();
        verify(mapper, never()).updateById(any(ToolDefinition.class));
    }
}
