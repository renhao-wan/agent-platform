package io.github.renhaowan.platform.gateway.registry;

import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.util.List;
import java.util.Optional;

/**
 * 工具注册表：按 gatewayId 作用域管理工具定义。
 * <p>
 * "有效工具" = 契约仍声明（present=1）且未被人工禁用（enabled=1）。两个开关分开存：
 * 契约对账只改 present，人工操作只改 enabled，互不覆盖。
 */
public interface ToolRegistryService {

    /** 可下发给模型的工具：present=1 且 enabled=1。 */
    List<ToolDefinition> listEnabled(String gatewayId);

    /** 可执行工具查询；已下线/已禁用与不存在一样返回 empty。 */
    Optional<ToolDefinition> find(String gatewayId, String name);

    /**
     * 管理端分页视图：包含已下线与已禁用的工具。
     * keyword 匹配工具名/描述/来源；sourceKey 精确过滤来源；state 为 enabled、disabled 或 stale。
     */
    PageResult<ToolDefinition> pageAll(String gatewayId, PageQuery page, String keyword,
                                       String sourceKey, String state);

    /**
     * 以一份完整契约为期望状态做对账：新增、更新、把本来源缺失的工具标记为下线。
     * 只有在成功解析整份契约后调用；任何冲突都在写入前抛出，调用方据此保留上一版数据。
     */
    SnapshotResult applySnapshot(String gatewayId, String sourceKey, List<ToolDefinition> desired);

    /** 人工启停；返回 false 表示工具不存在。 */
    boolean setEnabled(Long id, boolean enabled);

    /**
     * 更新管理员治理策略：启用状态、权限要求、人工确认。
     * <p>
     * 权限/确认的模式为 {@code contract}（跟随契约声明）或 {@code manual}（管理员显式设置）；
     * 为 null 表示本次不修改该项。契约同步永远不会覆盖这里写入的治理字段。
     */
    Optional<ToolDefinition> updatePolicy(Long id, ToolPolicyCommand command);

    /** 管理端提交的治理策略变更；字段为 null 表示保持原值。 */
    record ToolPolicyCommand(Boolean enabled, String permissionMode, String requiredPermission,
                             String confirmMode, Boolean requireConfirm) {
    }

    /**
     * 来源下线：把该来源仍在契约中的工具全部软下线（present=0），返回下线数量。
     * 不删行——保留 id、人工启停与审计；来源复活后下一轮对账自动恢复。
     */
    int retireSource(String gatewayId, String sourceKey);

    /** 一次对账的增量结果。 */
    record SnapshotResult(int added, int updated, int unchanged, int stale,
                          List<String> staleNames, List<BreakingChange> breakingChanges) {
    }

    /** 可能影响既有调用的契约变化（只用于告警与审计）。 */
    record BreakingChange(String toolName, String type, String detail) {
    }
}
