package io.github.renhaowan.platform.gateway.registry.impl;

import io.github.renhaowan.platform.gateway.registry.ToolInputSchema;
import io.github.renhaowan.platform.gateway.registry.ToolRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolDefinition;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;

/**
 * 新旧工具定义的破坏性变更识别。
 * <p>
 * 不求覆盖 OpenAPI 全量规则（那是 oasdiff 的职责），只回答与本平台相关的几类：
 * 调用路径变了、新增必填参数、参数类型变了、权限被收紧或撤销。识别结果只用于告警与审计，
 * 不阻断同步——阻断会让上游一次发布把整个来源的工具卡在旧版本。
 */
@Slf4j
final class ToolChangeAnalyzer {

    private ToolChangeAnalyzer() {
    }

    static List<ToolRegistryService.BreakingChange> compare(ToolDefinition old, ToolDefinition now) {
        List<ToolRegistryService.BreakingChange> changes = new ArrayList<>();
        if (!Objects.equals(old.getHttpMethod(), now.getHttpMethod())
                || !Objects.equals(old.getUrlTemplate(), now.getUrlTemplate())) {
            changes.add(new ToolRegistryService.BreakingChange(now.getName(), "ENDPOINT_CHANGED",
                    old.getHttpMethod() + " " + old.getUrlTemplate() + " -> "
                            + now.getHttpMethod() + " " + now.getUrlTemplate()));
        }

        ToolInputSchema oldSchema = schemaOf(old);
        ToolInputSchema newSchema = schemaOf(now);
        if (oldSchema != null && newSchema != null) {
            Set<String> oldRequired = new LinkedHashSet<>(oldSchema.requiredFields());
            Set<String> newRequired = new LinkedHashSet<>(newSchema.requiredFields());
            for (String name : newRequired) {
                if (!oldRequired.contains(name)) {
                    changes.add(new ToolRegistryService.BreakingChange(now.getName(), "REQUIRED_PARAM_ADDED", name));
                }
            }
            for (String name : newRequired) {
                String before = oldSchema.propertyType(name);
                String after = newSchema.propertyType(name);
                if (!before.isEmpty() && !after.isEmpty() && !before.equals(after)) {
                    changes.add(new ToolRegistryService.BreakingChange(now.getName(), "PARAM_TYPE_CHANGED",
                            name + ": " + before + " -> " + after));
                }
            }
        }

        String oldPermission = effectivePermission(old);
        String newPermission = effectivePermission(now);
        if (isBlank(oldPermission) && !isBlank(newPermission)) {
            changes.add(new ToolRegistryService.BreakingChange(now.getName(), "PERMISSION_RESTRICTED",
                    "null -> " + newPermission));
        } else if (!isBlank(oldPermission) && !isBlank(newPermission)
                && !oldPermission.equals(newPermission)) {
            changes.add(new ToolRegistryService.BreakingChange(now.getName(), "PERMISSION_CHANGED",
                    oldPermission + " -> " + newPermission));
        } else if (!isBlank(oldPermission) && isBlank(newPermission)) {
            // 声明被撤销通常意味着注解在重构中丢失；注册层会保留旧权限待管理员确认，不静默放开
            changes.add(new ToolRegistryService.BreakingChange(now.getName(), "PERMISSION_REMOVED",
                    oldPermission + " -> null"));
        }
        return changes;
    }

    private static String effectivePermission(ToolDefinition tool) {
        return isBlank(tool.getContractRequiredPermission()) ? null : tool.getContractRequiredPermission();
    }

    /** schema 损坏时记日志并跳过参数变更分析，不把空对象当成上一次的 schema 误报"新增必填"。 */
    private static ToolInputSchema schemaOf(ToolDefinition tool) {
        try {
            return ToolInputSchema.parse(tool);
        } catch (IllegalArgumentException e) {
            log.warn("工具 {} 的 input_schema 无法解析，跳过参数变更分析：{}", tool.getName(), e.getMessage());
            return null;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
