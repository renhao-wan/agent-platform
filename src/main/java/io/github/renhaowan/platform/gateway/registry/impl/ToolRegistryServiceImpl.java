package io.github.renhaowan.platform.gateway.registry.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.agent.auth.PermissionCodes;
import io.github.renhaowan.platform.common.PlatformToolNames;
import io.github.renhaowan.platform.common.QueryKeywords;
import io.github.renhaowan.platform.gateway.registry.ToolRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolDefinitionMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** ToolRegistryService 实现。 */
@Slf4j
@Service
public class ToolRegistryServiceImpl implements ToolRegistryService {

    private final ToolDefinitionMapper mapper;

    public ToolRegistryServiceImpl(ToolDefinitionMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<ToolDefinition> listEnabled(String gatewayId) {
        return mapper.selectList(new QueryWrapper<ToolDefinition>()
                .eq("gateway_id", gatewayId)
                .eq("present", 1)
                .eq("enabled", 1));
    }

    @Override
    public Optional<ToolDefinition> find(String gatewayId, String name) {
        return Optional.ofNullable(mapper.selectOne(new QueryWrapper<ToolDefinition>()
                .eq("gateway_id", gatewayId)
                .eq("name", name)
                .eq("present", 1)
                .eq("enabled", 1)));
    }

    @Override
    public List<ToolDefinition> listAll(String gatewayId, String keyword, String sourceKey, String state) {
        QueryWrapper<ToolDefinition> query = filteredQuery(gatewayId, keyword, sourceKey, state);
        query.orderByAsc("name");
        return mapper.selectList(query);
    }

    private QueryWrapper<ToolDefinition> filteredQuery(String gatewayId, String keyword,
                                                        String sourceKey, String state) {
        QueryWrapper<ToolDefinition> query = new QueryWrapper<>();
        query.eq("gateway_id", gatewayId);
        if (sourceKey != null && !sourceKey.isBlank()) {
            query.eq("source_key", sourceKey.strip());
        }
        if (state != null && !state.isBlank()) {
            switch (state.strip()) {
                case "enabled" -> query.eq("present", 1).eq("enabled", 1);
                case "disabled" -> query.eq("present", 1).eq("enabled", 0);
                case "stale" -> query.eq("present", 0);
                default -> throw new IllegalArgumentException("state 只能是 enabled、disabled 或 stale");
            }
        }
        String k = QueryKeywords.normalized(keyword);
        if (!k.isEmpty()) {
            String like = QueryKeywords.likePattern(k.toLowerCase());
            query.and(w -> w.apply("LOWER(name) LIKE {0}", like)
                    .or().apply("LOWER(description) LIKE {0}", like)
                    .or().apply("LOWER(source_key) LIKE {0}", like)
                    .or().apply("LOWER(operation_key) LIKE {0}", like)
                    .or().apply("LOWER(operation_id) LIKE {0}", like));
        }
        return query;
    }

    @Override
    @Transactional
    public SnapshotResult applySnapshot(String gatewayId, String sourceKey, List<ToolDefinition> desired) {
        Map<String, ToolDefinition> byOperationKey = new LinkedHashMap<>();
        Map<String, ToolDefinition> byName = new LinkedHashMap<>();
        for (ToolDefinition tool : desired) {
            if (tool.getName() == null || tool.getName().isBlank()) {
                throw new IllegalStateException("工具缺少模型名称");
            }
            if (tool.getOperationKey() == null || tool.getOperationKey().isBlank()) {
                throw new IllegalStateException("工具缺少接口身份：" + tool.getName());
            }
            if (PlatformToolNames.RESERVED.contains(tool.getName())
                    || tool.getName().startsWith(PlatformToolNames.NAMESPACE + "__")) {
                throw new IllegalStateException("工具名与平台内部工具冲突：" + tool.getName()
                        + " 为平台保留名");
            }
            if (byOperationKey.putIfAbsent(tool.getOperationKey(), tool) != null) {
                throw new IllegalStateException("契约内接口身份重复：" + tool.getOperationKey());
            }
            if (byName.putIfAbsent(tool.getName(), tool) != null) {
                throw new IllegalStateException("契约内工具名重复：" + tool.getName());
            }
        }

        List<ToolDefinition> existingForSource = mapper.selectList(new QueryWrapper<ToolDefinition>()
                .eq("gateway_id", gatewayId)
                .eq("source_key", sourceKey));
        Map<String, ToolDefinition> existingByOperationKey = new LinkedHashMap<>();
        for (ToolDefinition old : existingForSource) {
            if (old.getOperationKey() != null && !old.getOperationKey().isBlank()) {
                existingByOperationKey.put(old.getOperationKey(), old);
            }
        }

        // 模型函数名在网关内必须唯一：正常命名带来源命名空间不会冲突，这里兜底来源规范化撞名
        if (!byName.isEmpty()) {
            List<ToolDefinition> activeNamed = mapper.selectList(new QueryWrapper<ToolDefinition>()
                    .eq("gateway_id", gatewayId)
                    .eq("present", 1)
                    .in("name", byName.keySet()));
            for (ToolDefinition old : activeNamed) {
                if (old.getSourceKey() != null && !old.getSourceKey().equals(sourceKey)) {
                    throw new IllegalStateException("工具名冲突：" + old.getName()
                            + " 已由来源 " + old.getSourceKey() + " 声明");
                }
            }
        }

        int added = 0;
        int updated = 0;
        int unchanged = 0;
        int stale = 0;
        List<String> staleNames = new ArrayList<>();
        List<BreakingChange> breaking = new ArrayList<>();

        // 先把本来源已不在契约中的条目软下线，避免新工具复用同一模型名时撞唯一索引
        Set<String> desiredKeys = byOperationKey.keySet();
        for (ToolDefinition old : existingForSource) {
            String key = old.getOperationKey();
            boolean stillDesired = key != null && desiredKeys.contains(key);
            if (stillDesired || !Integer.valueOf(1).equals(old.getPresent())) {
                continue;
            }
            old.setPresent(0);
            old.setUpdatedAt(LocalDateTime.now());
            mapper.updateById(old);
            stale++;
            staleNames.add(old.getName());
            breaking.add(new BreakingChange(old.getName(), "REMOVED_ENDPOINT", "契约中已不存在"));
        }

        for (ToolDefinition tool : desired) {
            String hash = ContractHashes.of(tool);
            tool.setSourceKey(sourceKey);
            tool.setContractHash(hash);
            tool.setPresent(1);

            ToolDefinition old = existingByOperationKey.get(tool.getOperationKey());
            if (old == null) {
                // 全量导入不等于全量开放：新工具进入目录后默认禁用，由管理员挑选启用并配置治理策略
                tool.setEnabled(0);
                tool.setPermissionOverridden(0);
                tool.setConfirmOverridden(0);
                tool.setRequiredPermission(null);
                tool.setRequireConfirm(0);
                tool.setPermissionReviewRequired(0);
                tool.setRetainedRequiredPermission(null);
                LocalDateTime now = LocalDateTime.now();
                tool.setCreatedAt(now);
                tool.setUpdatedAt(now);
                mapper.insert(tool);
                added++;
                continue;
            }

            tool.setId(old.getId());
            tool.setCreatedAt(old.getCreatedAt());
            // 人工治理字段归管理员所有：契约同步只更新接口事实，绝不覆盖启用/权限/确认设置
            tool.setEnabled(old.getEnabled() == null ? 0 : old.getEnabled());
            tool.setPermissionOverridden(old.getPermissionOverridden() == null ? 0 : old.getPermissionOverridden());
            tool.setConfirmOverridden(old.getConfirmOverridden() == null ? 0 : old.getConfirmOverridden());
            tool.setRequiredPermission(old.getRequiredPermission());
            tool.setRequireConfirm(old.getRequireConfirm() == null ? 0 : old.getRequireConfirm());
            applyPermissionReview(old, tool);
            boolean hashChanged = !hash.equals(old.getContractHash());
            boolean contractColumnsChanged = !Objects.equals(old.getContractRequiredPermission(),
                    tool.getContractRequiredPermission())
                    || !Objects.equals(old.getContractRequireConfirm(), tool.getContractRequireConfirm());
            boolean contractChanged = hashChanged || contractColumnsChanged;
            boolean wasStale = !Integer.valueOf(1).equals(old.getPresent());

            if (!contractChanged && !wasStale) {
                unchanged++;
                continue;
            }
            if (hashChanged && !wasStale) {
                breaking.addAll(ToolChangeAnalyzer.compare(old, tool));
            }
            tool.setUpdatedAt(LocalDateTime.now());
            mapper.updateById(tool);
            updated++;
        }

        return new SnapshotResult(added, updated, unchanged, stale, staleNames, breaking);
    }

    @Override
    public boolean setEnabled(Long id, boolean enabled) {
        ToolDefinition tool = mapper.selectById(id);
        if (tool == null) {
            return false;
        }
        // 必须回写完整实体：同名字段是 ALWAYS 策略的列，
        // 用只含 id/enabled 的临时对象 updateById 会把它们一并置 NULL（权限校验与契约字段随之失效）。
        tool.setEnabled(enabled ? 1 : 0);
        tool.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(tool);
        return true;
    }

    @Override
    public Optional<ToolDefinition> updatePolicy(Long id, ToolPolicyCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        ToolDefinition tool = mapper.selectById(id);
        if (tool == null) {
            return Optional.empty();
        }
        if (command.enabled() != null) {
            tool.setEnabled(command.enabled() ? 1 : 0);
        }
        String permissionMode = normalizeMode(command.permissionMode(), "permissionMode");
        if ("contract".equals(permissionMode)) {
            tool.setPermissionOverridden(0);
            tool.setRequiredPermission(null);
            tool.setPermissionReviewRequired(0);
            tool.setRetainedRequiredPermission(null);
        } else if ("manual".equals(permissionMode)) {
            String requiredPermission = blankToNull(command.requiredPermission());
            if (requiredPermission != null && !PermissionCodes.isValidRequiredPermission(requiredPermission)) {
                throw new IllegalArgumentException(
                        "权限码格式不合法：需要具体权限码（如 booking:cancel），不支持通配：" + requiredPermission);
            }
            tool.setPermissionOverridden(1);
            tool.setRequiredPermission(requiredPermission);
            tool.setPermissionReviewRequired(0);
            tool.setRetainedRequiredPermission(null);
        }
        String confirmMode = normalizeMode(command.confirmMode(), "confirmMode");
        if ("contract".equals(confirmMode)) {
            tool.setConfirmOverridden(0);
            tool.setRequireConfirm(0);
        } else if ("manual".equals(confirmMode)) {
            if (command.requireConfirm() == null) {
                throw new IllegalArgumentException("confirmMode=manual 时必须提供 requireConfirm");
            }
            tool.setConfirmOverridden(1);
            tool.setRequireConfirm(command.requireConfirm() ? 1 : 0);
        }
        tool.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(tool);
        return Optional.of(tool);
    }

    private static String normalizeMode(String mode, String field) {
        if (mode == null) {
            return null;
        }
        String normalized = mode.trim().toLowerCase();
        if (normalized.isEmpty()) {
            return null;
        }
        if (!"contract".equals(normalized) && !"manual".equals(normalized)) {
            throw new IllegalArgumentException(field + " 只能是 contract 或 manual");
        }
        return normalized;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 契约移除权限声明时不能静默变公开：保留上一次生效权限并标记待确认，
     * 直到管理员在工具目录明确选择「跟随契约」或设置新的手工权限。
     */
    private static void applyPermissionReview(ToolDefinition old, ToolDefinition desired) {
        boolean adminOverride = old.getPermissionOverridden() != null && old.getPermissionOverridden() == 1;
        boolean review = old.getPermissionReviewRequired() != null && old.getPermissionReviewRequired() == 1;
        String retained = blankToNull(old.getRetainedRequiredPermission());
        String newContract = blankToNull(desired.getContractRequiredPermission());
        if (newContract != null) {
            review = false;
            retained = null;
        } else if (adminOverride) {
            review = false;
            retained = null;
        } else {
            String oldContract = blankToNull(old.getContractRequiredPermission());
            String oldEffective = blankToNull(old.effectiveRequiredPermission());
            if (oldContract != null && oldEffective != null) {
                review = true;
                retained = oldEffective;
            }
        }
        desired.setPermissionReviewRequired(review ? 1 : 0);
        desired.setRetainedRequiredPermission(review ? retained : null);
    }

    @Override
    @Transactional
    public int retireSource(String gatewayId, String sourceKey) {
        List<ToolDefinition> tools = mapper.selectList(new QueryWrapper<ToolDefinition>()
                .eq("gateway_id", gatewayId)
                .eq("source_key", sourceKey)
                .eq("present", 1));
        for (ToolDefinition tool : tools) {
            tool.setPresent(0);
            tool.setUpdatedAt(LocalDateTime.now());
            mapper.updateById(tool);
        }
        return tools.size();
    }
}
